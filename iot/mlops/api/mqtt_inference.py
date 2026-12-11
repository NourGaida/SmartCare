"""Bounded shadow inference over post-persistence MQTT measurements."""

import base64
import hashlib
import json
import logging
import math
import os
import random
import re
import signal
from collections import OrderedDict, deque
from datetime import UTC, datetime
from queue import Empty, Full, Queue
from threading import Event, Thread
from time import monotonic, perf_counter, time

import paho.mqtt.client as mqtt
import requests

from iot.mlops.features import WINDOW_SIZE
from iot.mlops.observability import Metrics, metrics_server

LOG = logging.getLogger("smartcare.ml.consumer")
BROKER = os.getenv("MQTT_HOST", "127.0.0.1")
PORT = int(os.getenv("MQTT_PORT", "1883"))
TOPIC = os.getenv("SMARTCARE_ML_INPUT_TOPIC", "smartcare/v1/persisted/+")
PREDICTIONS_TOPIC = os.getenv(
    "SMARTCARE_ML_OUTPUT_TOPIC", "smartcare/v1/ml/predictions"
)
API_URL = os.getenv("SMARTCARE_ML_API_URL", "http://127.0.0.1:8001/predict")
REQUEST_TIMEOUT_SECONDS = (1, 2)
LOGGER_FORMAT = "%(asctime)s %(levelname)s %(name)s %(message)s"
IDENTIFIER = re.compile(r"[A-Za-z0-9_.:-]{1,64}")


def limit(name, default, maximum):
    value = int(os.getenv(name, default))
    if not 1 <= value <= maximum:
        raise ValueError(f"{name} outside allowed range")
    return value


def parse_timestamp(value):
    if not isinstance(value, str) or len(value) > 48:
        raise ValueError("Invalid timestamp")
    stamp = datetime.fromisoformat(value)
    if stamp.tzinfo is None:
        raise ValueError("Timestamp must include a timezone")
    seconds = int(stamp.timestamp())
    if seconds < 0:
        raise ValueError("Timestamp precedes the epoch")
    return seconds


def checked_id(value):
    if not isinstance(value, str) or not IDENTIFIER.fullmatch(value):
        raise ValueError("Invalid identifier")
    return value


def normalise(data, allow_legacy=False):
    if not isinstance(data, dict):
        raise TypeError("Expected a JSON object")
    if data.get("schemaVersion") == 1 and "acquiredAtUtc" in data:
        owner = "boot:" + checked_id(data["bootId"])
        assignment = data.get("assignmentId")
        if assignment:
            owner += "|asg:" + checked_id(assignment)
        stamp = data["acquiredAtUtc"]
        valid = data.get("quality") == "good"
    elif allow_legacy:
        owner, assignment = checked_id(data["patientId"]), None
        stamp = data["timestamp"]
        valid = data.get("valid") is True and data.get("quality") == "GOOD"
    else:
        raise ValueError("Unsupported MQTT measurement schema")
    return (
        checked_id(data["deviceId"]),
        owner,
        assignment,
        parse_timestamp(stamp),
        valid,
    )


def _prediction_id(device_id, window_owner, window_end):
    raw = f"{device_id}|{window_owner}|{window_end}".encode()
    return (
        "p1_"
        + base64.urlsafe_b64encode(hashlib.sha256(raw).digest()).decode("ascii")[:22]
    )


def build_prediction(device_id, owner, assignment, window, result):
    score, threshold = result["anomalyScore"], result.get("threshold")
    if (
        type(score) not in (float, int)
        or not math.isfinite(score)
        or (
            threshold is not None
            and (type(threshold) not in (float, int) or not math.isfinite(threshold))
        )
        or type(result.get("flagged")) is not bool
        or result.get("mode") != "shadow"
    ):
        raise ValueError("Invalid inference response")
    window_end = window[-1]["timestampSeconds"]
    return {
        "schemaVersion": 1,
        "predictionId": _prediction_id(device_id, owner, window_end),
        "deviceId": device_id,
        "assignmentId": assignment,
        "windowStart": window[0]["timestampSeconds"],
        "windowEnd": window_end,
        "windowSize": len(window),
        "anomalyScore": score,
        "threshold": threshold,
        "isAnomaly": result["flagged"],
        "modelChecksum": result.get("modelChecksum"),
        "modelVersion": result.get("modelVersion"),
        "mode": "shadow",
        "clinicalAlert": False,
        "createdAt": datetime.now(UTC).isoformat(),
    }


class Worker:
    def __init__(
        self,
        *,
        max_buffers=256,
        queue_size=128,
        window_size=WINDOW_SIZE,
        ttl_seconds=120,
        stale_seconds=120,
        max_payload=8192,
        attempts=3,
        allow_legacy=False,
        post=None,
    ):
        if not 1 <= window_size <= WINDOW_SIZE:
            raise ValueError("Window exceeds the serving feature contract")
        self.buffers = OrderedDict()
        self.queue = Queue(maxsize=queue_size)
        self.max_buffers, self.window_size = max_buffers, window_size
        self.ttl_seconds, self.stale_seconds, self.max_payload = (
            ttl_seconds,
            stale_seconds,
            max_payload,
        )
        self.attempts, self.allow_legacy, self.post = attempts, allow_legacy, post
        self.metrics, self.stop = Metrics(), Event()
        self.connected_before = False
        for name in ("queue_depth", "buffer_count", "mqtt_connected"):
            self.metrics.set(f"ml_worker_{name}", 0)
        self.metrics.set("ml_worker_queue_capacity", queue_size)
        for name in (
            "received",
            "rejected",
            "stale",
            "duplicate",
            "queue_dropped",
            "buffers_evicted",
            "expired",
            "missing",
            "predictions",
            "publish_failed",
            "reconnect",
            "inference_failed",
            "inference_retried",
            "publish_retried",
        ):
            self.metrics.increment(f"ml_worker_{name}_total", 0)

    def count(self, reason):
        self.metrics.increment(f"ml_worker_{reason}_total")

    def enqueue(self, client, userdata, message):
        self.count("received")
        if len(message.payload) > self.max_payload:
            self.count("rejected")
            return
        try:
            self.queue.put_nowait((message.topic, message.payload))
        except Full:
            self.count("queue_dropped")
        self.metrics.set("ml_worker_queue_depth", self.queue.qsize())

    def expire(self, now):
        while self.buffers:
            _, (last_seen, _) = next(iter(self.buffers.items()))
            if now - last_seen < self.ttl_seconds:
                break
            self.buffers.popitem(last=False)
            self.count("expired")
        self.metrics.set("ml_worker_buffer_count", len(self.buffers))

    def observe(self, topic, payload):
        data = json.loads(payload)
        device, owner, assignment, seconds, valid = normalise(data, self.allow_legacy)
        if not self.allow_legacy and topic != TOPIC.removesuffix("+") + device:
            raise ValueError("MQTT topic does not match measurement")
        if self.stale_seconds and abs(time() - seconds) > self.stale_seconds:
            self.count("stale")
            return None
        now = monotonic()
        self.expire(now)
        key = (device, owner)
        previous = self.buffers.get(key)
        window = previous[1] if previous else deque(maxlen=self.window_size)
        if window and seconds <= window[-1]["timestampSeconds"]:
            self.count("duplicate")
            return None
        hr, spo2 = data.get("heartRate"), data.get("spo2")
        if (
            not valid
            or type(hr) not in (int, float)
            or type(spo2) not in (int, float)
            or not (30 <= hr <= 220 and 50 <= spo2 <= 100)
        ):
            self.buffers.pop(key, None)
            self.metrics.set("ml_worker_buffer_count", len(self.buffers))
            self.count("missing")
            return None
        if window and seconds != window[-1]["timestampSeconds"] + 1:
            window.clear()
        if previous is None and len(self.buffers) == self.max_buffers:
            self.buffers.popitem(last=False)
            self.count("buffers_evicted")
        window.append({"timestampSeconds": seconds, "heartRate": hr, "spo2": spo2})
        self.buffers[key] = (now, window)
        self.buffers.move_to_end(key)
        self.metrics.set("ml_worker_buffer_count", len(self.buffers))
        return (
            (device, owner, assignment, list(window))
            if len(window) == self.window_size
            else None
        )

    def retry(self, operation, errors, retry_metric):
        for attempt in range(self.attempts):
            try:
                return operation()
            except errors as exc:
                response = getattr(exc, "response", None)
                if response is not None and response.status_code not in (
                    429,
                    500,
                    502,
                    503,
                    504,
                ):
                    raise
                if attempt + 1 == self.attempts or self.stop.wait(
                    min(2, 0.15 * 2**attempt + random.random() / 10)
                ):
                    raise
                self.count(retry_metric)

    def process(self, client, topic, payload):
        try:
            observation = self.observe(topic, payload)
        except (ValueError, KeyError, TypeError, OverflowError):
            self.count("rejected")
            return
        if observation is None:
            return
        device, owner, assignment, window = observation
        correlation = _prediction_id(device, owner, window[-1]["timestampSeconds"])

        def infer():
            response = (self.post or requests.post)(
                API_URL,
                json={"deviceId": device, "measurements": window},
                timeout=REQUEST_TIMEOUT_SECONDS,
                allow_redirects=False,
                headers={"X-Request-ID": correlation},
            )
            response.raise_for_status()
            return response.json()

        started = perf_counter()
        try:
            result = self.retry(
                infer, (requests.RequestException,), "inference_retried"
            )
            prediction = build_prediction(device, owner, assignment, window, result)
        except (
            requests.RequestException,
            ValueError,
            KeyError,
            TypeError,
            OverflowError,
        ) as exc:
            self.count("inference_failed")
            LOG.warning(
                "inference_failed request_id=%s error_type=%s",
                correlation,
                type(exc).__name__,
            )
            return
        finally:
            self.metrics.observe(
                "ml_worker_inference_ms", (perf_counter() - started) * 1000
            )

        if client is None:
            return
        encoded = json.dumps(prediction, allow_nan=False)

        def publish():
            sent = client.publish(PREDICTIONS_TOPIC, encoded, qos=1)
            if sent.rc != mqtt.MQTT_ERR_SUCCESS:
                raise RuntimeError("MQTT publish refused")
            sent.wait_for_publish(timeout=2)
            if not sent.is_published():
                raise TimeoutError("MQTT publish acknowledgement timed out")

        try:
            self.retry(
                publish, (RuntimeError, ValueError, TimeoutError), "publish_retried"
            )
            self.count("predictions")
        except (RuntimeError, ValueError, TimeoutError) as exc:
            self.count("publish_failed")
            LOG.warning(
                "publication_failed request_id=%s error_type=%s",
                correlation,
                type(exc).__name__,
            )

    def on_connect(self, client, userdata, flags, reason_code, properties):
        if reason_code != 0:
            LOG.warning("mqtt_connect_failed")
            return
        if self.connected_before:
            self.count("reconnect")
        self.connected_before = True
        self.metrics.set("ml_worker_mqtt_connected", 1)
        client.subscribe(TOPIC, qos=1)

    def on_disconnect(self, client, userdata, flags, reason_code, properties):
        self.metrics.set("ml_worker_mqtt_connected", 0)

    def run(self, client):
        while not self.stop.is_set():
            try:
                topic, payload = self.queue.get(timeout=0.5)
            except Empty:
                self.expire(monotonic())
                continue
            self.metrics.set("ml_worker_queue_depth", self.queue.qsize())
            try:
                self.process(client, topic, payload)
            finally:
                self.queue.task_done()


def main():
    logging.basicConfig(level=logging.INFO, format=LOGGER_FORMAT)
    with requests.Session() as session:
        session.trust_env = False
        worker = Worker(
            max_buffers=limit("SMARTCARE_ML_MAX_BUFFERS", 256, 4096),
            queue_size=limit("SMARTCARE_ML_MAX_QUEUE", 128, 4096),
            window_size=limit("SMARTCARE_ML_WINDOW_SIZE", WINDOW_SIZE, WINDOW_SIZE),
            ttl_seconds=limit("SMARTCARE_ML_BUFFER_TTL_SECONDS", 120, 3600),
            stale_seconds=limit("SMARTCARE_ML_STALE_SECONDS", 120, 3600),
            max_payload=limit("SMARTCARE_ML_MAX_MQTT_BYTES", 8192, 65536),
            attempts=limit("SMARTCARE_ML_MAX_ATTEMPTS", 3, 5),
            post=session.post,
        )
        if worker.window_size != WINDOW_SIZE:
            raise ValueError(
                "SMARTCARE_ML_WINDOW_SIZE is incompatible with the configured feature schema"
            )
        client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2)
        client.on_connect, client.on_disconnect, client.on_message = (
            worker.on_connect,
            worker.on_disconnect,
            worker.enqueue,
        )
        client.reconnect_delay_set(min_delay=1, max_delay=30)
        client.max_queued_messages_set(worker.queue.maxsize)
        client.max_inflight_messages_set(8)
        if os.getenv("MQTT_USERNAME"):
            client.username_pw_set(
                os.environ["MQTT_USERNAME"], os.getenv("MQTT_PASSWORD")
            )
        host = os.getenv("SMARTCARE_ML_METRICS_HOST", "127.0.0.1")
        with metrics_server(
            worker.metrics, host, 9101, "ml_worker_rss_bytes"
        ) as metrics:
            metrics_thread = Thread(target=metrics.serve_forever, daemon=True)
            metrics_thread.start()
            for signum in (signal.SIGTERM, signal.SIGINT):
                signal.signal(signum, lambda *_: worker.stop.set())
            client.connect_async(BROKER, PORT, keepalive=60)
            client.loop_start()
            try:
                worker.run(client)
            finally:
                client.disconnect()
                client.loop_stop()
                metrics.shutdown()
                metrics_thread.join()


if __name__ == "__main__":
    main()
