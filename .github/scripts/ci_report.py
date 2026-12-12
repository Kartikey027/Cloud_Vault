#!/usr/bin/env python3
"""Publish the backend build/test outcome as a GitHub check run.

GitHub Actions already stores the full log, but this check run carries a
compact, self-contained report (test totals, failing tests, Maven [ERROR]
lines) so the result can be reviewed from the API or the commit page without
downloading log archives.

The script never fails the job: if the report cannot be published it prints a
warning and exits 0.
"""

from __future__ import annotations

import argparse
import glob
import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

MAX_TEXT = 60_000
MAX_SUMMARY = 60_000
MAX_DETAIL = 4_000


def head_tail(text: str, head: int = 2_600, tail: int = 1_400) -> str:
    """Shortens a long message while keeping both ends; "Caused by" is usually near the end."""
    text = text.strip()
    if len(text) <= head + tail:
        return text
    return f"{text[:head]}\n... {len(text) - head - tail} characters omitted ...\n{text[-tail:]}"


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--log", required=True, help="Path to the captured Maven log")
    parser.add_argument(
        "--reports", required=True, help="Directory containing surefire/failsafe reports"
    )
    parser.add_argument("--exit-code", required=True, help="Exit code of the Maven command")
    parser.add_argument("--name", required=True, help="Name of the check run to create")
    return parser.parse_args()


def read_log(path: str) -> str:
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            return handle.read()
    except OSError:
        return ""


def collect_tests(reports_dir: str) -> tuple[dict[str, int], list[dict[str, str]]]:
    """Return (totals, failures) parsed from surefire/failsafe XML reports."""
    totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0, "files": 0}
    failures: list[dict[str, str]] = []
    pattern = os.path.join(reports_dir, "**", "TEST-*.xml")
    for path in sorted(glob.glob(pattern, recursive=True)):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        totals["files"] += 1
        for key in ("tests", "failures", "errors", "skipped"):
            try:
                totals[key] += int(root.get(key, "0"))
            except ValueError:
                pass
        for case in root.iter("testcase"):
            for kind in ("failure", "error"):
                node = case.find(kind)
                if node is None:
                    continue
                failures.append(
                    {
                        "test": f'{case.get("classname", "?")}.{case.get("name", "?")}',
                        "kind": kind,
                        "message": head_tail(node.get("message") or "")[:MAX_DETAIL],
                        "details": head_tail(node.text or "")[:MAX_DETAIL],
                    }
                )
    return totals, failures


def read_json(path: str) -> object | None:
    try:
        with open(path, "r", encoding="utf-8") as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return None


def openapi_section(reports_dir: str) -> str:
    """The exported OpenAPI document, when it is not what is committed.

    The frontend generates its typed client from openapi/cloudvault-v1.json, so a stale copy is
    contract drift. The document is attached to the check run in full, so that it can be committed
    without downloading the build artifact.
    """
    exported = read_json(os.path.join(reports_dir, "openapi.json"))
    if exported is None:
        return ""
    committed = read_json(
        os.path.join(reports_dir, "..", "..", "openapi", "cloudvault-v1.json")
    )
    if committed == exported:
        return ""
    document = json.dumps(exported, separators=(",", ":"), ensure_ascii=False)
    return (
        "## OpenAPI document\n\n"
        "`openapi/cloudvault-v1.json` is not what this build serves. Replace it with the document "
        "below (minified to fit; any formatting will do) and run `npm run gen:api` in `frontend/`.\n\n"
        f"<details><summary>openapi.json ({len(document)} characters)</summary>\n\n"
        f"```json\n{document}\n```\n\n"
        "</details>\n"
    )


def maven_error_lines(log: str) -> list[str]:
    seen: set[str] = set()
    lines: list[str] = []
    for line in log.splitlines():
        stripped = line.strip()
        if stripped.startswith("[ERROR]") and stripped not in seen:
            seen.add(stripped)
            lines.append(stripped)
    return lines


ANSI = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
REQUEST_ID = re.compile(r"\[cloudvault,[^\]]*\]")
# A line that starts a new log record or a new Maven/surefire event.
NEW_EVENT = re.compile(
    r"^(\d{4}-\d{2}-\d{2}[T ]|\[(INFO|WARNING|ERROR|DEBUG)\]|Tests run:|Running |\s*$)"
)
# A line that continues an exception: an indented frame, "Caused by:", or a qualified class name
# followed by a colon. The exact layout differs between logback, Maven and the test frameworks, so
# the rule is deliberately structural rather than tied to one stack-trace format.
CONTINUATION = re.compile(
    r"^(?:\s+\S|[A-Za-z_$][\w$]*(?:\.[\w$]+)+.*?:|Caused by:|Suppressed:|\+ "
    r"|\[CIRCULAR REFERENCE\])"
)


def block_rank(block: str) -> int:
    """0 for startup failures and exceptions with a cause, 1 for request errors, 2 for the rest,
    3 for warnings."""
    if "Application run failed" in block or "Caused by:" in block:
        return 0
    if re.search(r"(?:^|\s)WARN\s", block):
        return 3
    return 1 if re.search(r"\[cloudvault,[0-9a-f-]{8,}\]", block) else 2


def server_error_blocks(log: str, max_blocks: int = 12, max_lines: int = 60) -> list[str]:
    """Application ERROR and WARN records with their exceptions, de-duplicated by first line."""
    lines = [ANSI.sub("", line).rstrip() for line in log.splitlines()]
    blocks: list[str] = []
    seen: set[str] = set()
    index = 0
    while index < len(lines) and len(blocks) < 5 * max_blocks:
        line = lines[index]
        # Application log lines are "<timestamp> ERROR [cloudvault,<requestId>] ..."; Maven's
        # own "[ERROR] ..." lines do not match, because "ERROR" is not at a word start.
        if not re.search(r"(?:^|\s)(ERROR|FATAL|WARN)\s", line) or NEW_EVENT.match(line) is None:
            index += 1
            continue
        # Framework warnings are noise; keep only the application's own.
        if re.search(r"(?:^|\s)WARN\s", line) and ".cloudvault." not in line:
            index += 1
            continue
        block = [line]
        index += 1
        while index < len(lines) and len(block) < max_lines:
            following = lines[index]
            if NEW_EVENT.match(following) or not CONTINUATION.match(following):
                break
            block.append(following)
            index += 1
        key = REQUEST_ID.sub("[cloudvault]", block[0])
        if key in seen:
            continue
        seen.add(key)
        blocks.append("\n".join(block))
    blocks.sort(key=block_rank)
    return blocks[:max_blocks]


def truncate(text: str, limit: int) -> str:
    if len(text) <= limit:
        return text
    marker = "\n\n... output truncated ...\n"
    return text[: limit - len(marker)] + marker


def build_report(
    exit_code: int,
    totals: dict[str, int],
    failures: list[dict[str, str]],
    log: str,
    openapi: str = "",
) -> tuple[str, str, str]:
    passed = exit_code == 0
    title = "Build and tests passed" if passed else f"Build failed (exit code {exit_code})"
    summary = "\n".join(
        [
            f"**{title}**",
            "",
            f"- Tests run: {totals['tests']}",
            f"- Failures: {totals['failures']}",
            f"- Errors: {totals['errors']}",
            f"- Skipped: {totals['skipped']}",
            f"- Report files: {totals['files']}",
        ]
    )

    parts: list[str] = []
    if failures:
        parts.append("## Failing tests\n")
        for failure in failures:
            parts.append(f"### {failure['test']} ({failure['kind']})\n")
            if failure["message"]:
                parts.append("```\n" + failure["message"] + "\n```\n")
            if failure["details"]:
                parts.append("```\n" + failure["details"] + "\n```\n")
    server_errors = server_error_blocks(log) if not passed else []
    if server_errors:
        parts.append("## Server-side errors\n")
        for block in server_errors:
            parts.append("```\n" + block + "\n```\n")
    errors = maven_error_lines(log)
    if not passed and errors:
        parts.append("## Maven error lines\n")
        parts.append("```\n" + "\n".join(errors) + "\n```\n")
    if not passed and not failures and not errors:
        parts.append("## Last 200 log lines\n")
        parts.append("```\n" + "\n".join(log.splitlines()[-200:]) + "\n```\n")
    if passed and not failures:
        parts.append("All tests passed; there are no failures to report.\n")

    text = "\n".join(parts)
    if openapi:
        # The document is the part that has to arrive complete, so the rest gives way to it.
        text = truncate(text, max(MAX_TEXT - len(openapi), 0)) + openapi
    return title, truncate(summary, MAX_SUMMARY), truncate(text, MAX_TEXT)


def publish(
    repo: str,
    token: str,
    sha: str,
    name: str,
    conclusion: str,
    title: str,
    summary: str,
    text: str,
) -> None:
    payload = {
        "name": name,
        "head_sha": sha,
        "status": "completed",
        "conclusion": conclusion,
        "output": {"title": title[:255], "summary": summary, "text": text},
    }
    request = urllib.request.Request(
        f"https://api.github.com/repos/{repo}/check-runs",
        data=json.dumps(payload).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "Content-Type": "application/json",
        },
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            body = json.loads(response.read().decode("utf-8"))
            print(f"Published check run {body.get('id')}: {body.get('html_url')}")
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", "replace")[:500]
        print(f"::warning::Could not publish CI report: HTTP {exc.code} {detail}")
    except Exception as exc:  # noqa: BLE001 - reporting must never fail the job
        print(f"::warning::Could not publish CI report: {exc}")


def main() -> int:
    args = parse_args()
    try:
        exit_code = int(args.exit_code)
    except ValueError:
        exit_code = 1

    log = read_log(args.log)
    totals, failures = collect_tests(args.reports)
    title, summary, text = build_report(
        exit_code, totals, failures, log, openapi_section(args.reports)
    )
    print(summary)

    repo = os.environ.get("GITHUB_REPOSITORY")
    token = os.environ.get("GH_TOKEN")
    sha = os.environ.get("GITHUB_SHA")
    if repo and token and sha:
        publish(
            repo,
            token,
            sha,
            args.name,
            "success" if exit_code == 0 else "failure",
            title,
            summary,
            text,
        )
    else:
        print("::warning::GITHUB_REPOSITORY, GITHUB_SHA or GH_TOKEN missing; report not published.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
