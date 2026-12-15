#!/usr/bin/env python3
"""Publish a perf/load.py report as a GitHub check run.

The numbers are a baseline rather than a gate, so this script never fails the
job: it attaches the Markdown report to the commit, where it can be read from
the API or the commit page without downloading the artifact.

When there is no report, because the load test did not run or stopped before it
wrote one, the check run says so and carries the end of the backend log.
"""

from __future__ import annotations

import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from ci_report import MAX_TEXT, publish, truncate  # noqa: E402 - the path has to be set first

LOG_LINES = 200


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", required=True, help="JSON report written by perf/load.py")
    parser.add_argument("--markdown", required=True, help="Markdown report written by perf/load.py")
    parser.add_argument(
        "--backend-log", help="Log of the backend under test, shown when there is no report"
    )
    parser.add_argument("--name", default="load-baseline", help="Name of the check run to create")
    parser.add_argument("--exit-code", default="0", help="Exit code of the load run")
    return parser.parse_args()


def publish_missing(args: argparse.Namespace, reason: str) -> None:
    """Reports on the commit that no baseline was measured, with the end of the backend log."""
    repo = os.environ.get("GITHUB_REPOSITORY")
    token = os.environ.get("GH_TOKEN")
    sha = os.environ.get("GITHUB_SHA")
    if not (repo and token and sha):
        print("::warning::GITHUB_REPOSITORY, GITHUB_SHA or GH_TOKEN missing; report not published.")
        return
    text = ""
    if args.backend_log:
        try:
            with open(args.backend_log, encoding="utf-8", errors="replace") as handle:
                lines = handle.read().splitlines()
            text = (
                f"## Last {LOG_LINES} lines of the backend log\n\n```\n"
                + "\n".join(lines[-LOG_LINES:])
                + "\n```\n"
            )
        except OSError as error:
            text = f"The backend log could not be read: {error}"
    publish(
        repo,
        token,
        sha,
        args.name,
        "failure",
        "No load baseline: the load test wrote no report",
        f"**No load baseline was measured.** The load test did not run, or stopped before it "
        f"wrote a report ({reason}).",
        truncate(text, MAX_TEXT),
    )


def main() -> int:
    args = parse_args()
    try:
        with open(args.markdown, encoding="utf-8") as handle:
            markdown = handle.read()
        with open(args.report, encoding="utf-8") as handle:
            report = json.load(handle)
    except (OSError, ValueError) as error:
        print(f"::warning::No load report to publish: {error}")
        publish_missing(args, str(error))
        return 0

    scenario_count = len(report.get("scenarios", []))
    print(markdown)

    repo = os.environ.get("GITHUB_REPOSITORY")
    token = os.environ.get("GH_TOKEN")
    sha = os.environ.get("GITHUB_SHA")
    if not (repo and token and sha):
        print("::warning::GITHUB_REPOSITORY, GITHUB_SHA or GH_TOKEN missing; report not published.")
        return 0
    publish(
        repo,
        token,
        sha,
        args.name,
        "success" if args.exit_code == "0" else "failure",
        f"Load baseline: {scenario_count} scenarios",
        markdown,
        markdown,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
