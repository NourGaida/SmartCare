"""Measure an isolated SmartCare inference container with synthetic HTTP requests."""

import argparse
import json
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from statistics import mean
from time import perf_counter
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def measure(url, requests, concurrency):
    payload = json.dumps(
        {
            "deviceId": "benchmark-fixture",
            "measurements": [
                {"timestampSeconds": index, "heartRate": 72 + index, "spo2": 98}
                for index in range(5)
            ],
        }
    ).encode()

    def send(_):
        started = perf_counter()
        request = Request(
            url, data=payload, headers={"Content-Type": "application/json"}
        )
        try:
            with urlopen(request, timeout=5) as response:
                result = json.load(response)
                if response.status != 200 or result["clinicalAlert"] is not False:
                    raise ValueError("Unexpected prediction contract")
            return 200, (perf_counter() - started) * 1000
        except HTTPError as error:
            error.close()
            return error.code, None

    if send(0)[0] != 200:
        raise ValueError("Benchmark warm-up failed")
    started = perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        responses = list(pool.map(send, range(requests)))
    wall = perf_counter() - started
    counts = Counter(status for status, _ in responses)
    timings = sorted(latency for _, latency in responses if latency is not None)
    summary = {
        "requests": requests,
        "concurrency": concurrency,
        "status_counts": dict(counts),
        "wall_seconds": wall,
        "successful_requests_per_second": len(timings) / wall,
    }
    if timings:
        summary["mean_ms"] = mean(timings)
        for percentile in (50, 95, 99):
            summary[f"p{percentile}_ms"] = timings[
                (len(timings) * percentile + 99) // 100 - 1
            ]
    return summary


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", default="http://127.0.0.1:8001/predict")
    parser.add_argument("--requests", type=int, default=200)
    parser.add_argument("--concurrency", type=int, default=2)
    args = parser.parse_args()
    if not 1 <= args.requests <= 10000 or not 1 <= args.concurrency <= 32:
        parser.error("Use 1–10000 requests and 1–32 concurrent clients")
    print(json.dumps(measure(args.url, args.requests, args.concurrency), indent=2))


if __name__ == "__main__":
    main()
