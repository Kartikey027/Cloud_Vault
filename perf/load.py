#!/usr/bin/env python3
"""Measure the upload and listing baseline of a running CloudVault API.

The script drives the public API the way the browser does — start an upload
session, send the parts, complete it; list a folder — and reports latency
percentiles and throughput per scenario. It needs nothing but the standard
library and a reachable API:

    python3 perf/load.py --base-url http://localhost:8080 --out perf/report.json

The numbers describe one machine and one run; they are a baseline to compare
against, not a capacity plan. A run is aborted when the API answers 429, so a
measurement is never taken through the rate limiter.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import http.client
import json
import os
import platform
import socket
import sys
import threading
import time
import uuid
from dataclasses import dataclass, field
from typing import Callable
from urllib.parse import urlsplit

PASSWORD = "load test horse battery staple"
KIB = 1024
MIB = 1024 * 1024


class ApiError(RuntimeError):
    pass


@dataclass
class Response:
    status: int
    body: bytes
    seconds: float

    def json(self) -> object:
        return json.loads(self.body.decode("utf-8"))


class Client:
    """One keep-alive connection per thread, so that latency is the API's and not the handshake's."""

    def __init__(self, base_url: str) -> None:
        parts = urlsplit(base_url)
        self.host = parts.hostname or "localhost"
        self.port = parts.port or (443 if parts.scheme == "https" else 80)
        self.secure = parts.scheme == "https"
        self.token: str | None = None
        self._local = threading.local()

    def _connection(self) -> http.client.HTTPConnection:
        connection = getattr(self._local, "connection", None)
        if connection is None:
            connection = (
                http.client.HTTPSConnection(self.host, self.port, timeout=120)
                if self.secure
                else http.client.HTTPConnection(self.host, self.port, timeout=120)
            )
            # Without this a small request waits for the peer's delayed ACK, which would add
            # tens of milliseconds that belong to this script and not to the API.
            connection.connect()
            connection.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            self._local.connection = connection
        return connection

    def request(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        content_type: str = "application/json",
        headers: dict[str, str] | None = None,
    ) -> Response:
        all_headers = {"Accept": "application/json"}
        if body is not None:
            all_headers["Content-Type"] = content_type
            all_headers["Content-Length"] = str(len(body))
        if self.token:
            all_headers["Authorization"] = f"Bearer {self.token}"
        if headers:
            all_headers.update(headers)
        started = time.perf_counter()
        connection = self._connection()
        try:
            connection.request(method, path, body=body, headers=all_headers)
            raw = connection.getresponse()
            payload = raw.read()
        except (http.client.HTTPException, OSError) as error:
            # A keep-alive connection the server closed is retried once on a new one.
            self._local.connection = None
            connection = self._connection()
            try:
                connection.request(method, path, body=body, headers=all_headers)
                raw = connection.getresponse()
                payload = raw.read()
            except (http.client.HTTPException, OSError) as retry_error:
                raise ApiError(f"{method} {path} failed: {retry_error}") from error
        elapsed = time.perf_counter() - started
        if raw.status == 429:
            raise ApiError(f"{method} {path} was rate limited; raise the limits for a baseline run")
        return Response(raw.status, payload, elapsed)

    def json_request(self, method: str, path: str, payload: object | None = None) -> Response:
        body = None if payload is None else json.dumps(payload).encode("utf-8")
        return self.request(method, path, body)

    def expect(self, response: Response, status: int, what: str) -> Response:
        if response.status != status:
            raise ApiError(
                f"{what}: expected {status}, got {response.status} "
                f"({response.body[:300].decode('utf-8', 'replace')})"
            )
        return response


@dataclass
class Scenario:
    name: str
    description: str
    concurrency: int
    unit: str
    count: int
    results: list[float] = field(default_factory=list)
    sizes: list[int] = field(default_factory=list)
    seconds: float = 0.0

    def record(self, seconds: float, size: int = 0) -> None:
        self.results.append(seconds)
        self.sizes.append(size)

    def summary(self) -> dict[str, object]:
        ordered = sorted(self.results)
        count = len(ordered)
        if count == 0:
            raise ApiError(f"{self.name}: nothing was measured")
        total_bytes = sum(self.sizes)
        return {
            "name": self.name,
            "description": self.description,
            "concurrency": self.concurrency,
            "operations": count,
            "unit": self.unit,
            "p50_ms": round(percentile(ordered, 0.50) * 1000, 1),
            "p95_ms": round(percentile(ordered, 0.95) * 1000, 1),
            "p99_ms": round(percentile(ordered, 0.99) * 1000, 1),
            "mean_ms": round(sum(ordered) / count * 1000, 1),
            "max_ms": round(ordered[-1] * 1000, 1),
            "wall_seconds": round(self.seconds, 2),
            "operations_per_second": round(count / self.seconds, 2) if self.seconds else None,
            "mib_per_second": round(total_bytes / MIB / self.seconds, 2)
            if total_bytes and self.seconds
            else None,
        }


def percentile(ordered: list[float], fraction: float) -> float:
    """Nearest-rank percentile of an already sorted list."""
    index = min(len(ordered) - 1, max(0, int(round(fraction * (len(ordered) - 1)))))
    return ordered[index]


class Load:
    def __init__(self, client: Client, verbose: bool) -> None:
        self.client = client
        self.verbose = verbose

    def log(self, message: str) -> None:
        if self.verbose:
            print(message, flush=True)

    def register_and_sign_in(self) -> None:
        email = f"load-{uuid.uuid4()}@example.com"
        self.client.expect(
            self.client.json_request(
                "POST",
                "/api/v1/auth/register",
                {"email": email, "password": PASSWORD, "displayName": "Load Test"},
            ),
            201,
            "register",
        )
        login = self.client.expect(
            self.client.json_request("POST", "/api/v1/auth/login", {"email": email, "password": PASSWORD}),
            200,
            "login",
        )
        self.client.token = login.json()["accessToken"]  # type: ignore[index]

    def create_folder(self, name: str, parent_id: str | None = None) -> str:
        response = self.client.expect(
            self.client.json_request("POST", "/api/v1/folders", {"name": name, "parentId": parent_id}),
            201,
            "create folder",
        )
        return response.json()["id"]  # type: ignore[index]

    def upload(self, folder_id: str, name: str, data: bytes, chunk_size: int | None = None) -> float:
        """One file through the API; returns the seconds from the first request to the last."""
        started = time.perf_counter()
        payload: dict[str, object] = {"fileName": name, "folderId": folder_id, "size": len(data)}
        if chunk_size is not None:
            payload["chunkSize"] = chunk_size
        session = self.client.expect(
            self.client.json_request("POST", "/api/v1/uploads", payload), 201, "start upload"
        ).json()
        upload_id = session["id"]  # type: ignore[index]
        part_count = session["partCount"]  # type: ignore[index]
        part_size = session["chunkSize"]  # type: ignore[index]
        for number in range(1, part_count + 1):
            part = data[(number - 1) * part_size : number * part_size]
            self.client.expect(
                self.client.request(
                    "PUT",
                    f"/api/v1/uploads/{upload_id}/parts/{number}",
                    body=part,
                    content_type="application/octet-stream",
                    headers={"X-Content-SHA256": hashlib.sha256(part).hexdigest()},
                ),
                200,
                f"part {number}",
            )
        self.client.expect(
            self.client.json_request("POST", f"/api/v1/uploads/{upload_id}/complete"), 200, "complete"
        )
        return time.perf_counter() - started

    def run(self, scenario: Scenario, operation: Callable[[int], tuple[float, int]]) -> None:
        self.log(f"- {scenario.name}: {scenario.description}")
        started = time.perf_counter()
        with concurrent.futures.ThreadPoolExecutor(max_workers=scenario.concurrency) as pool:
            futures = [pool.submit(operation, index) for index in range(scenario.count)]
            for future in futures:
                seconds, size = future.result()
                scenario.record(seconds, size)
        scenario.seconds = time.perf_counter() - started


def measure(client: Client, options: argparse.Namespace) -> dict[str, object]:
    load = Load(client, options.verbose)
    load.register_and_sign_in()
    scenarios: list[Scenario] = []

    # ---- Listing --------------------------------------------------------------------------------
    listing_folder = load.create_folder("Listing")
    small = os.urandom(options.small_size)
    seed = Scenario(
        "seed", "seeding the listing folder", options.seed_concurrency, "files", options.seed_files
    )
    load.run(seed, lambda index: (load.upload(listing_folder, f"file-{index:05d}.bin", small), len(small)))
    load.log(f"  seeded {options.seed_files} files of {options.small_size} bytes")

    for limit in options.listing_limits:
        path = f"/api/v1/folders/{listing_folder}/children?limit={limit}"
        for _ in range(options.warmup):
            client.expect(client.request("GET", path), 200, "warm-up listing")
        scenario = Scenario(
            f"listing-{limit}",
            f"GET /api/v1/folders/{{folderId}}/children?limit={limit} over "
            f"{options.seed_files} files",
            options.listing_concurrency,
            "requests",
            options.listing_requests,
        )
        load.run(
            scenario,
            lambda index, path=path: (
                client.expect(client.request("GET", path), 200, "listing").seconds,
                0,
            ),
        )
        scenarios.append(scenario)

    # ---- Uploads --------------------------------------------------------------------------------
    upload_folder = load.create_folder("Uploads")
    for spec in options.uploads:
        size = spec["size"]
        count = spec["count"]
        chunk = spec.get("chunk")
        data = os.urandom(size)
        label = f"{size // MIB} MiB" if size >= MIB else f"{size // KIB} KiB"
        scenario = Scenario(
            f"upload-{label.replace(' ', '')}",
            f"upload {count} x {label}"
            + (f" in {chunk // MIB} MiB parts" if chunk else " in one request per part of the default size"),
            spec["concurrency"],
            "uploads",
            count,
        )
        load.run(
            scenario,
            lambda index, data=data, chunk=chunk, label=label: (
                load.upload(upload_folder, f"{label.replace(' ', '-')}-{index:03d}.bin", data, chunk),
                len(data),
            ),
        )
        scenarios.append(scenario)

    return {
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "baseUrl": options.base_url,
        "host": {
            "name": socket.gethostname(),
            "platform": platform.platform(),
            "python": platform.python_version(),
            "cpus": os.cpu_count(),
        },
        "settings": {
            "seedFiles": options.seed_files,
            "smallFileBytes": options.small_size,
            "listingLimits": options.listing_limits,
            "listingRequests": options.listing_requests,
            "listingConcurrency": options.listing_concurrency,
        },
        "scenarios": [scenario.summary() for scenario in scenarios],
    }


def render_markdown(report: dict[str, object]) -> str:
    host = report["host"]  # type: ignore[index]
    lines = [
        "# Load baseline",
        "",
        f"Measured at {report['generatedAt']} against `{report['baseUrl']}` "
        f"on {host['name']} ({host['platform']}, {host['cpus']} CPUs, Python {host['python']}).",  # type: ignore[index]
        "",
        "| Scenario | What | Concurrency | Operations | p50 | p95 | p99 | Max | Throughput |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for scenario in report["scenarios"]:  # type: ignore[index]
        throughput = f"{scenario['operations_per_second']} {scenario['unit']}/s"
        if scenario["mib_per_second"]:
            throughput += f", {scenario['mib_per_second']} MiB/s"
        lines.append(
            f"| {scenario['name']} | {scenario['description']} | {scenario['concurrency']} | "
            f"{scenario['operations']} | {scenario['p50_ms']} ms | {scenario['p95_ms']} ms | "
            f"{scenario['p99_ms']} ms | {scenario['max_ms']} ms | {throughput} |"
        )
    lines.append("")
    return "\n".join(lines)


def upload_spec(value: str) -> dict[str, object]:
    """`size:count:concurrency[:chunk]` with sizes in bytes."""
    parts = value.split(":")
    if len(parts) not in (3, 4):
        raise argparse.ArgumentTypeError("expected size:count:concurrency[:chunk]")
    try:
        spec: dict[str, object] = {
            "size": int(parts[0]),
            "count": int(parts[1]),
            "concurrency": int(parts[2]),
        }
        if len(parts) == 4:
            spec["chunk"] = int(parts[3])
    except ValueError as error:
        raise argparse.ArgumentTypeError(str(error)) from error
    return spec


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--out", help="Write the JSON report to this file")
    parser.add_argument("--markdown", help="Write the Markdown report to this file")
    parser.add_argument("--seed-files", type=int, default=200)
    parser.add_argument("--seed-concurrency", type=int, default=8)
    parser.add_argument("--small-size", type=int, default=4 * KIB)
    parser.add_argument("--listing-limits", type=lambda value: [int(v) for v in value.split(",")], default=[50, 200])
    parser.add_argument("--listing-requests", type=int, default=300)
    parser.add_argument("--warmup", type=int, default=5, help="Unmeasured listing requests per limit")
    parser.add_argument("--listing-concurrency", type=int, default=4)
    parser.add_argument(
        "--upload",
        dest="uploads",
        action="append",
        type=upload_spec,
        default=None,
        help="size:count:concurrency[:chunk] in bytes; repeatable",
    )
    parser.add_argument("--quiet", dest="verbose", action="store_false")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    if args.uploads is None:
        args.uploads = [
            {"size": 64 * KIB, "count": 100, "concurrency": 8},
            {"size": 8 * MIB, "count": 16, "concurrency": 4},
            {"size": 40 * MIB, "count": 4, "concurrency": 2, "chunk": 8 * MIB},
        ]
    try:
        report = measure(Client(args.base_url), args)
    except ApiError as error:
        print(f"Load run failed: {error}", file=sys.stderr)
        return 1
    markdown = render_markdown(report)
    print(markdown)
    if args.out:
        with open(args.out, "w", encoding="utf-8") as handle:
            json.dump(report, handle, indent=2)
            handle.write("\n")
    if args.markdown:
        with open(args.markdown, "w", encoding="utf-8") as handle:
            handle.write(markdown)
    return 0


if __name__ == "__main__":
    sys.exit(main())
