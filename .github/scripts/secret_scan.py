#!/usr/bin/env python3
"""Scan the tracked files for committed secrets.

The scan is deliberately dependency-free and runs on every push: it looks for
the shapes of real credentials (private keys, cloud and platform tokens, JWTs)
and for assignments that give a password or secret a long literal value. Values
that are obviously placeholders or test fixtures are allowed; everything else
fails the build.

    python3 .github/scripts/secret_scan.py             # scan the working tree
    python3 .github/scripts/secret_scan.py --self-test # check the rules themselves

A finding is reported with its file, line and rule, and the value is masked, so
the report itself never repeats a secret.
"""

from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from dataclasses import dataclass

MAX_FILE_BYTES = 2 * 1024 * 1024

# Paths that never hold project secrets: generated bundles, lock files with
# integrity hashes, and the scan's own samples.
SKIP_SUFFIXES = (
    ".png",
    ".jpg",
    ".jpeg",
    ".gif",
    ".ico",
    ".webp",
    ".woff",
    ".woff2",
    ".ttf",
    ".pdf",
    ".zip",
    ".jar",
    ".lock",
)
SKIP_NAMES = ("package-lock.json", "pnpm-lock.yaml", "yarn.lock", "Cargo.lock")

# File names that must never be tracked, whatever they contain.
FORBIDDEN_NAMES = re.compile(
    r"(^|/)(?:\.env(?:\.(?!example$)[A-Za-z0-9_-]+)?|id_rsa|id_ed25519|"
    r"[^/]+\.(?:pem|key|p12|pfx|jks|keystore))$"
)

# A value that is a placeholder, a fixture or a reference to the environment.
PLACEHOLDER = re.compile(
    r"^(?:"
    r"change[-_ ]?me.*|example.*|placeholder.*|dummy.*|redacted.*|your[-_ ].*|"
    r"replace[-_ ].*|test[-_ ]only.*|local[-_ ]only.*|dev[-_ ]only.*|"
    r"x{3,}|.{0,3}|foo|bar|baz|minioadmin|password|secret|token|"
    r"\$\{.*\}|\$\(.*\)|\{\{.*\}\}|<.*>|\*+"
    r")$",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class Rule:
    name: str
    pattern: re.Pattern[str]
    # Group 1, when present, is the value that is checked against PLACEHOLDER.
    value_group: int | None = None


RULES = (
    Rule(
        "private key",
        re.compile(r"-----BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY-----"),
    ),
    Rule("AWS access key id", re.compile(r"\b(?:AKIA|ASIA)[0-9A-Z]{16}\b")),
    Rule("GitHub token", re.compile(r"\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36,}\b")),
    Rule("GitHub fine-grained token", re.compile(r"\bgithub_pat_[A-Za-z0-9_]{22,}\b")),
    Rule("Slack token", re.compile(r"\bxox[abposr]-[A-Za-z0-9-]{10,}\b")),
    Rule("Google API key", re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b")),
    Rule("Stripe live key", re.compile(r"\b[rs]k_live_[0-9A-Za-z]{16,}\b")),
    Rule(
        "JSON web token",
        re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"),
    ),
    Rule(
        "literal secret",
        # key = "value" / key: value, where the value is at least 16 characters of
        # secret-shaped text and is not a function call or a placeholder. The value
        # must end at a delimiter, so that a shorter prefix of it is not accepted.
        re.compile(
            r"(?i)\b(?:[a-z0-9_.-]*(?:password|passwd|secret|token|api[_-]?key|"
            r"access[_-]?key|private[_-]?key|client[_-]?secret)[a-z0-9_.-]*)"
            r"\s*[:=]\s*[\"']?"
            r"([A-Za-z0-9+/=_-]{16,})"
            r"(?![A-Za-z0-9+/=_-])"
            r"[\"']?(?!\s*[\(\[{])"
        ),
        value_group=1,
    ),
)

# A line that says so is a fixture (a sample token in a test), not a credential. The marker
# may sit on the line itself or on the comment line right above it, and only waives the
# generic rule; a line that holds a real key or token is still reported.
FIXTURE_MARKER = re.compile(r"secret-scan:\s*fixture", re.IGNORECASE)

SELF_TEST_POSITIVE = (
    ("private key", "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEA\n"),
    ("AWS access key id", "aws_access_key_id = AKIAIOSFODNN7EXAMPLE"),
    ("GitHub token", "token: ghp_" + "a" * 36),
    ("GitHub fine-grained token", "github_pat_" + "b" * 22 + "_" + "c" * 30),
    ("Slack token", "SLACK_TOKEN=xoxb-123456789012-abcdefghijkl"),
    ("Google API key", "key=AIza" + "d" * 35),
    ("Stripe live key", "stripe = sk_live_" + "e" * 24),
    (
        "JSON web token",
        "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZGEifQ." + "f" * 32,
    ),
    ("literal secret", "CLOUDVAULT_JWT_SECRET=" + "g" * 40),
    ("literal secret", 'password: "' + "h" * 20 + '"'),
)

SELF_TEST_NEGATIVE = (
    "POSTGRES_PASSWORD=change-me",
    "CLOUDVAULT_JWT_SECRET=",
    "secret: ${CLOUDVAULT_JWT_SECRET}",
    "secret: test-only-jwt-secret-0123456789-abcdefghijklmnopqrstuvwxyz",
    "password: validateNewPassword(password),",
    "const accessToken = session.accessToken;",
    "token: <your-token>",
    "client_secret: {{ vault.client_secret }}",
    "api_key = os.environ['API_KEY']",
    "The token is rotated every 15 minutes and never written to a log.",
    "AWS_ACCESS_KEY_ID is read from the environment.",
    'private static final String TOKEN = "aBcDeFgHiJkLmNoPqRsTuVwXyZ0123456789-_abc"; // secret-scan: fixture',
    '// secret-scan: fixture\nprivate static final String TOKEN = "aBcDeFgHiJkLmNoPqRsTuVwXyZ0123456789-_abc";',
)


@dataclass(frozen=True)
class Finding:
    path: str
    line: int
    rule: str
    preview: str


def mask(value: str) -> str:
    """Enough of the value to recognise it, never enough to use it."""
    visible = min(4, len(value) // 4)
    return value[:visible] + "*" * min(8, max(4, len(value) - visible))


def scan_text(path: str, text: str) -> list[Finding]:
    findings: list[Finding] = []
    lines = text.splitlines()
    for number, line in enumerate(lines, start=1):
        above = lines[number - 2] if number > 1 else ""
        marked = FIXTURE_MARKER.search(line) or FIXTURE_MARKER.search(above)
        for rule in RULES:
            for match in rule.pattern.finditer(line):
                if rule.value_group is not None:
                    value = match.group(rule.value_group)
                    if PLACEHOLDER.match(value) or marked:
                        continue
                else:
                    value = match.group(0)
                findings.append(Finding(path, number, rule.name, mask(value)))
    return findings


def is_binary(data: bytes) -> bool:
    return b"\0" in data[:8192]


def tracked_files(root: str) -> list[str]:
    result = subprocess.run(
        ["git", "-C", root, "ls-files", "-z"],
        check=True,
        capture_output=True,
    )
    return [name for name in result.stdout.decode("utf-8", "replace").split("\0") if name]


def scan_repository(root: str) -> list[Finding]:
    findings: list[Finding] = []
    # The samples the self-test checks the rules with live in this file, so it is the one file
    # that is never scanned. Everything else is.
    own_path = os.path.realpath(__file__)
    for name in tracked_files(root):
        if FORBIDDEN_NAMES.search(name):
            findings.append(Finding(name, 0, "forbidden file name", name))
            continue
        if name.endswith(SKIP_SUFFIXES) or os.path.basename(name) in SKIP_NAMES:
            continue
        if os.path.realpath(os.path.join(root, name)) == own_path:
            continue
        path = os.path.join(root, name)
        try:
            if os.path.getsize(path) > MAX_FILE_BYTES:
                continue
            with open(path, "rb") as handle:
                data = handle.read()
        except OSError:
            continue
        if is_binary(data):
            continue
        findings.extend(scan_text(name, data.decode("utf-8", "replace")))
    return findings


def self_test() -> int:
    failures = 0
    for rule_name, sample in SELF_TEST_POSITIVE:
        if not any(finding.rule == rule_name for finding in scan_text("sample", sample)):
            print(f"SELF-TEST FAILED: '{rule_name}' was not detected in {sample!r}")
            failures += 1
    for sample in SELF_TEST_NEGATIVE:
        detected = scan_text("sample", sample)
        if detected:
            print(f"SELF-TEST FAILED: {sample!r} was reported as {detected[0].rule}")
            failures += 1
    if failures:
        print(f"{failures} self-test failure(s).")
        return 1
    print(
        f"Self-test passed: {len(SELF_TEST_POSITIVE)} secrets detected, "
        f"{len(SELF_TEST_NEGATIVE)} safe lines ignored."
    )
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", default=".", help="Repository root (default: the current directory)")
    parser.add_argument("--self-test", action="store_true", help="Check the rules instead of the repository")
    args = parser.parse_args()

    if args.self_test:
        return self_test()

    findings = scan_repository(args.root)
    if not findings:
        print("No secrets found in the tracked files.")
        return 0
    print(f"{len(findings)} possible secret(s) found:")
    for finding in findings:
        location = f"{finding.path}:{finding.line}" if finding.line else finding.path
        print(f"  {location}: {finding.rule} ({finding.preview})")
    print(
        "\nRemove the value and read it from the environment. If it is a fixture or a "
        "placeholder, make it look like one (for example 'test-only-…' or 'change-me')."
    )
    return 1


if __name__ == "__main__":
    sys.exit(main())
