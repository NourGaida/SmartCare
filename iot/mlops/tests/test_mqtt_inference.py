from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import pytest
import requests
from fastapi.testclient import TestClient

from iot.mlops.api import main, mqtt_inference


DEVICE = "sc-ml-validation"
PATIENT = "fixture-patient"
START = datetime(2026, 1, 1, tzinfo=timezone.utc)


@pytest.fixture(autouse=True)
def worker():
    return mqtt_inference.Worker(stale_seconds=0, allow_legacy=True, attempts=1)


def mqtt_client():
    client = Mock()
    client.publish.return_value.rc = mqtt_inference.mqtt.MQTT_ERR_SUCCESS
    client.publish.return_value.is_published.return_value = True
    return client


def handle(worker, client, msg):
    worker.process(client, msg.topic, msg.payload)


def reading(index, **overrides):
    return {
        "deviceId": DEVICE,
        "patientId": PATIENT,
        "timestamp": (START + timedelta(seconds=index)).isoformat(),
        "valid": True,
        "quality": "GOOD",
        "heartRate": 125,
        "spo2": 93,
        **overrides,
    }


def message(payload, topic=f"smartcare/v1/devices/{DEVICE}/readings"):
    return SimpleNamespace(topic=topic, payload=json.dumps(payload).encode())


def test_mqtt_shadow_observes_actual_prediction_without_publishing_an_alert(monkeypatch, worker, caplog):
    results = []
    consumer = mqtt_client()
    with TestClient(main.app) as api:
        def post(url, *, json, timeout, **options):
            assert url == mqtt_inference.API_URL
            assert timeout == mqtt_inference.REQUEST_TIMEOUT_SECONDS
            response = api.post("/predict", json=json)
            results.append(response.json())
            return response

        request = Mock(side_effect=post)
        monkeypatch.setattr(mqtt_inference.requests, "post", request)
        for index in range(mqtt_inference.WINDOW_SIZE):
            handle(worker, consumer, message(reading(index)))

    assert len(results) == request.call_count == 1
    result = results[0]
    assert result["mode"] == "shadow"
    assert result["clinicalAlert"] is False
    assert DEVICE not in caplog.text and PATIENT not in caplog.text
    # The shadow consumer publishes the experimental prediction (never an alert/rule topic).
    consumer.publish.assert_called_once()
    assert consumer.publish.call_args.args[0] == mqtt_inference.PREDICTIONS_TOPIC
    published = json.loads(consumer.publish.call_args.args[1])
    assert published["clinicalAlert"] is False
    assert published["mode"] == "shadow"
    assert published["isAnomaly"] == result["flagged"]


def test_slow_inference_times_out_and_rule_detection_continues(monkeypatch, worker, caplog):
    monkeypatch.syspath_prepend(str(Path(__file__).resolve().parents[2] / "detection"))
    import mqtt_detector as rule

    def post(url, *, json, timeout, **options):
        assert url == mqtt_inference.API_URL
        assert len(json["measurements"]) == mqtt_inference.WINDOW_SIZE
        assert timeout == mqtt_inference.REQUEST_TIMEOUT_SECONDS
        # Transport double: the candidate would respond after the configured timeout.
        raise requests.ReadTimeout("candidate response overdue")

    request = Mock(side_effect=post)
    monkeypatch.setattr(mqtt_inference.requests, "post", request)
    monkeypatch.setattr(rule, "event_manager", rule.EventManager())
    consumer = mqtt_client()
    rule_client = Mock()
    rule_client.publish.return_value.rc = rule.mqtt.MQTT_ERR_SUCCESS

    for index in range(12):
        row = reading(index)
        handle(worker, consumer, message(row))
        rule_measurement = {
            "deviceId": DEVICE,
            "bootId": "fixture-rules-fallback",
            "sequence": index,
            "acquiredAtUtc": row["timestamp"],
            "quality": "good",
            "heartRate": row["heartRate"],
            "spo2": row["spo2"],
        }
        rule.on_message(rule_client, None, message(rule_measurement, f"{rule.MQTT_PREFIX}/{DEVICE}"))

    assert request.call_count == 12 - mqtt_inference.WINDOW_SIZE + 1
    assert "inference_failed" in caplog.text
    worker_logs = " ".join(record.message for record in caplog.records if record.name == mqtt_inference.LOG.name)
    assert "candidate response overdue" not in worker_logs and DEVICE not in worker_logs
    consumer.publish.assert_not_called()
    events = [json.loads(call.kwargs["payload"]) for call in rule_client.publish.call_args_list]
    assert [event["eventType"] for event in events] == ["ANOMALY_STARTED", "SUSTAINED_ANOMALY_CONFIRMED"]


@pytest.mark.parametrize("updates", [{"valid": False, "quality": "INVALID"}, {"heartRate": 221}])
def test_ineligible_mqtt_sample_clears_the_window(monkeypatch, worker, updates):
    request = Mock()
    monkeypatch.setattr(mqtt_inference.requests, "post", request)
    for index in range(mqtt_inference.WINDOW_SIZE - 1):
        handle(worker, None, message(reading(index)))
    handle(worker, None, message(reading(index + 1, **updates)))
    request.assert_not_called()
    assert (DEVICE, PATIENT) not in worker.buffers
    assert worker.metrics.counters["ml_worker_missing_total"] == 1


def v1_persisted(index, boot="boot-a", **overrides):
    """SmartCare V1 measurement as re-published by the API after the MongoDB write."""
    return {
        "schemaVersion": 1,
        "deviceId": DEVICE,
        "bootId": boot,
        "sequence": index + 1,
        "acquiredAtUtc": (START + timedelta(seconds=index)).isoformat().replace("+00:00", "Z"),
        "quality": "good",
        "reason": None,
        "heartRate": 125,
        "spo2": 93,
        "clockStatus": "synced",
        "source": "simulated",
        **overrides,
    }


def test_v1_persisted_messages_feed_shadow_scoring_per_boot(monkeypatch, worker):
    calls = []
    monkeypatch.setattr(mqtt_inference.requests, "post",
                        lambda url, *, json, timeout, **options: calls.append(json) or Mock(
                            raise_for_status=lambda: None,
                            json=lambda: {"anomalyScore": 0.1, "flagged": False, "mode": "shadow"}))
    topic = f"smartcare/v1/persisted/{DEVICE}"
    for index in range(mqtt_inference.WINDOW_SIZE - 1):
        handle(worker, None, message(v1_persisted(index), topic))
    # A reboot must not complete the previous boot's window.
    handle(worker, None, message(v1_persisted(4, boot="boot-b"), topic))
    assert calls == []
    handle(worker, None, message(v1_persisted(4), topic))
    assert len(calls) == 1
    assert calls[0]["deviceId"] == DEVICE
    assert [m["heartRate"] for m in calls[0]["measurements"]] == [125.0] * mqtt_inference.WINDOW_SIZE


def test_v1_invalid_sample_resets_the_window(monkeypatch, worker):
    calls = []
    monkeypatch.setattr(mqtt_inference.requests, "post", lambda *a, **k: calls.append(k))
    topic = f"smartcare/v1/persisted/{DEVICE}"
    for index in range(3):
        handle(worker, None, message(v1_persisted(index), topic))
    handle(worker, None, message(
        v1_persisted(3, quality="invalid", heartRate=None, spo2=None, reason="no_finger"), topic))
    handle(worker, None, message(v1_persisted(4), topic))
    assert calls == []
    assert len(worker.buffers[(DEVICE, "boot:boot-a")][1]) == 1


def test_default_input_is_the_persisted_topic():
    assert mqtt_inference.TOPIC == "smartcare/v1/persisted/+"


def test_reassignment_within_a_boot_isolates_windows_by_assignment(monkeypatch, worker):
    # Two patients share one device/boot (a reassignment mid-boot). The API tags each
    # persisted measurement with a trusted assignmentId; a sample from the new assignment
    # must never complete the previous patient's window (Â§14 patient isolation).
    calls = []
    monkeypatch.setattr(mqtt_inference.requests, "post",
                        lambda url, *, json, timeout, **options: calls.append(json) or Mock(
                            raise_for_status=lambda: None,
                            json=lambda: {"anomalyScore": 0.1, "flagged": False, "mode": "shadow"}))
    topic = f"smartcare/v1/persisted/{DEVICE}"
    # Patient A fills four of five slots in boot-a.
    for index in range(mqtt_inference.WINDOW_SIZE - 1):
        handle(worker, None, message(v1_persisted(index, assignmentId="a1_AAA"), topic))
    # The device is reassigned to patient B mid-boot; B's sample must not complete A's window.
    handle(worker, None, message(v1_persisted(4, assignmentId="a1_BBB"), topic))
    assert calls == []
    # A's own fifth sample completes only A's window, with A's data exclusively.
    handle(worker, None, message(v1_persisted(4, assignmentId="a1_AAA"), topic))
    assert len(calls) == 1
    assert [m["heartRate"] for m in calls[0]["measurements"]] == [125.0] * mqtt_inference.WINDOW_SIZE
    # The two patients are tracked in separate windows keyed by boot + assignment.
    assert (DEVICE, "boot:boot-a|asg:a1_AAA") in worker.buffers
    assert (DEVICE, "boot:boot-a|asg:a1_BBB") in worker.buffers


def test_published_prediction_carries_assignment_and_provenance(monkeypatch, worker):
    monkeypatch.setattr(mqtt_inference.requests, "post",
                        lambda url, *, json, timeout, **options: Mock(
                            raise_for_status=lambda: None,
                            json=lambda: {"anomalyScore": 0.2, "threshold": 0.1, "flagged": True,
                                          "mode": "shadow", "modelChecksum": "abc123"}))
    consumer = mqtt_client()
    topic = f"smartcare/v1/persisted/{DEVICE}"
    for index in range(mqtt_inference.WINDOW_SIZE):
        handle(worker, consumer, message(v1_persisted(index, assignmentId="a1_XYZ"), topic))
    consumer.publish.assert_called_once()
    assert consumer.publish.call_args.args[0] == mqtt_inference.PREDICTIONS_TOPIC
    pred = json.loads(consumer.publish.call_args.args[1])
    assert pred["deviceId"] == DEVICE
    assert pred["assignmentId"] == "a1_XYZ"
    assert pred["isAnomaly"] is True
    assert pred["clinicalAlert"] is False
    assert pred["mode"] == "shadow"
    assert pred["modelChecksum"] == "abc123"
    assert pred["windowSize"] == mqtt_inference.WINDOW_SIZE
    assert pred["predictionId"].startswith("p1_")


def test_prediction_id_is_deterministic_and_window_specific():
    assert mqtt_inference._prediction_id("d", "o", 5) == mqtt_inference._prediction_id("d", "o", 5)
    assert mqtt_inference._prediction_id("d", "o", 5) != mqtt_inference._prediction_id("d", "o", 6)
    assert mqtt_inference._prediction_id("d", "a", 5) != mqtt_inference._prediction_id("d", "b", 5)


def test_worker_bounds_queue_buffers_and_payload(monkeypatch):
    worker = mqtt_inference.Worker(queue_size=2, max_buffers=2, stale_seconds=0, ttl_seconds=5, allow_legacy=True)
    client = mqtt_client()
    clock = Mock(return_value=10)
    monkeypatch.setattr(mqtt_inference, "monotonic", clock)
    for index in range(3):
        worker.enqueue(client, None, message(reading(index)))
        handle(worker, client, message(reading(index, deviceId=f"device-{index}")))
    worker.enqueue(client, None, SimpleNamespace(payload=b"x" * 9000, topic="ignored"))
    assert worker.queue.qsize() == len(worker.buffers) == 2
    clock.return_value = 16
    worker.expire(clock())
    assert not worker.buffers
    metrics = worker.metrics.counters
    assert metrics["ml_worker_queue_dropped_total"] == 1
    assert metrics["ml_worker_buffers_evicted_total"] == 1
    assert metrics["ml_worker_expired_total"] == 2
    assert metrics["ml_worker_rejected_total"] == 1


def test_worker_ignores_duplicate_out_of_order_stale_and_wrong_topic(monkeypatch):
    worker = mqtt_inference.Worker(stale_seconds=10)
    monkeypatch.setattr(mqtt_inference, "time", lambda: START.timestamp())
    topic = f"smartcare/v1/persisted/{DEVICE}"
    for index in (0, 1, 1, 0, 40):
        handle(worker, None, message(v1_persisted(index), topic))
    handle(worker, None, message(v1_persisted(3), "wrong/topic"))
    assert worker.metrics.counters["ml_worker_duplicate_total"] == 2
    assert worker.metrics.counters["ml_worker_stale_total"] == 1
    assert worker.metrics.counters["ml_worker_rejected_total"] == 1
    assert len(next(iter(worker.buffers.values()))[1]) == 2


def test_worker_retries_broker_ack_and_preserves_prediction_id(monkeypatch, worker):
    worker.attempts = 2
    worker.stop.wait = Mock(return_value=False)
    response = Mock()
    response.json.return_value = {"anomalyScore": 0.4, "flagged": False, "mode": "shadow"}
    worker.post = Mock(side_effect=[requests.ConnectionError("unavailable"), response])
    client = mqtt_client()
    client.publish.return_value.is_published.side_effect = [False, True]
    for index in range(worker.window_size):
        handle(worker, client, message(reading(index)))
    first, second = [call.args[1] for call in client.publish.call_args_list]
    assert first == second
    assert worker.metrics.counters["ml_worker_inference_retried_total"] == 1
    assert worker.metrics.counters["ml_worker_publish_retried_total"] == 1
    worker.on_connect(client, None, None, 0, None)
    worker.on_disconnect(client, None, None, 0, None)
    worker.on_connect(client, None, None, 0, None)
    assert worker.metrics.counters["ml_worker_reconnect_total"] == 1
