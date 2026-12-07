"""Bounded process metrics for the private SmartCare network."""

import os
from collections import defaultdict
from http.server import BaseHTTPRequestHandler, HTTPServer
from math import isfinite, log
from pathlib import Path
from threading import Lock

LATENCY_BOUNDS = (1, 2, 5, 10, 20, 50, 100, 250, 500, 1000)


def rss_bytes():
    if os.name != "posix":
        return float("NaN")
    try:
        return int(Path("/proc/self/statm").read_text().split()[1]) * os.sysconf(
            "SC_PAGE_SIZE"
        )
    except (OSError, ValueError, IndexError):
        return float("NaN")


def metrics_server(metrics, host, port, rss_metric):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path != "/metrics":
                self.send_error(404)
                return
            metrics.set(rss_metric, rss_bytes())
            body = metrics.render().encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_):
            pass

    class Server(HTTPServer):
        def get_request(self):
            connection, address = super().get_request()
            connection.settimeout(2)
            return connection, address

    return Server((host, port), Handler)


class Metrics:
    def __init__(self):
        self.lock = Lock()
        self.counters = defaultdict(float)
        self.gauges = {}
        self.histograms = {}

    def increment(self, name, value=1):
        with self.lock:
            self.counters[name] += value

    def set(self, name, value):
        with self.lock:
            self.gauges[name] = value

    def observe(self, name, value, bounds=LATENCY_BOUNDS):
        if not isfinite(value):
            return
        with self.lock:
            buckets = self.histograms.setdefault(
                name, [bounds, [0] * (len(bounds) + 1), 0.0]
            )
            for index, bound in enumerate(bounds):
                if value <= bound:
                    buckets[1][index] += 1
            buckets[1][-1] += 1
            buckets[2] += value

    def render(self):
        with self.lock:
            lines = []
            for values, kind in ((self.counters, "counter"), (self.gauges, "gauge")):
                for name, value in sorted(values.items()):
                    rendered = value if isfinite(value) else "NaN"
                    lines.extend(
                        [
                            f"# TYPE smartcare_{name} {kind}",
                            f"smartcare_{name} {rendered}",
                        ]
                    )
            for name, (bounds, counts, total) in sorted(self.histograms.items()):
                prefix = f"smartcare_{name}"
                lines.append(f"# TYPE {prefix} histogram")
                for bound, count in zip([*bounds, "+Inf"], counts, strict=True):
                    lines.append(f'{prefix}_bucket{{le="{bound}"}} {count}')
                lines.extend([f"{prefix}_count {counts[-1]}", f"{prefix}_sum {total}"])
            return "\n".join(lines) + "\n"


def population_stability(reference, observed, alpha=0.5):
    ref_total, obs_total = (
        sum(reference) + alpha * len(reference),
        sum(observed) + alpha * len(observed),
    )
    ref = [(count + alpha) / ref_total for count in reference]
    obs = [(count + alpha) / obs_total for count in observed]
    return sum(
        (actual - expected) * log(actual / expected)
        for expected, actual in zip(ref, obs, strict=True)
    )


class DriftMonitor:
    def __init__(self, reference, metrics, minimum_samples=250):
        self.metrics = metrics
        self.minimum_samples = minimum_samples
        self.reference = reference
        self.observed = {
            key: [0] * len(spec["counts"]) for key, spec in reference.items()
        }
        self.lock = Lock()
        self.count = 0
        self.metrics.set("ml_drift_reference_available", int(bool(reference)))
        self.metrics.set("ml_drift_samples", 0)

    def record(self, values):
        if not self.reference:
            return
        with self.lock:
            self.count += 1
            for key, spec in self.reference.items():
                index = sum(values[key] >= bound for bound in spec["edges"])
                self.observed[key][index] += 1
            if self.count >= self.minimum_samples:
                self.metrics.set("ml_drift_samples", self.count)
                for key, spec in self.reference.items():
                    psi = population_stability(spec["counts"], self.observed[key])
                    self.metrics.set(f"ml_drift_psi_{key}", psi)
                    self.metrics.set(f"ml_drift_warning_{key}", int(psi >= 0.2))
                    self.observed[key] = [0] * len(spec["counts"])
                self.count = 0
