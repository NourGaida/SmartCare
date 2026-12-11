"""Â§15 clinical-safety regressions.

SmartCare's Isolation Forest is an experimental anomaly-scoring model, not a
clinically validated diagnostic system. These tests pin the guarantees that keep
it in shadow mode: it never raises a clinical alert, and the rule-based detector
stays independent of the ML path.
"""
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

from fastapi.testclient import TestClient

from iot.mlops.api import main, mqtt_inference


DEVICE = "sc-safety"
PATIENT = "safety-patient"
START = datetime(2026, 1, 1, tzinfo=timezone.utc)


def _window(client):
    rows = [
        {"timestampSeconds": i, "heartRate": 220, "spo2": 50}  # extreme but in-range
        for i in range(main.WINDOW_SIZE)
    ]
    return client.post("/predict", json={"deviceId": DEVICE, "measurements": rows}).json()


def test_predict_never_raises_a_clinical_alert_even_for_extreme_input():
    with TestClient(main.app) as client:
        result = _window(client)
        assert result["mode"] == "shadow"
        assert result["clinicalAlert"] is False


def test_model_info_declares_no_clinical_validation():
    with TestClient(main.app) as client:
        assert client.get("/model-info").json()["clinicalValidation"] is False


def test_shadow_consumer_only_publishes_experimental_predictions(monkeypatch):
    monkeypatch.setattr(
        mqtt_inference.requests, "post",
        lambda url, *, json, timeout, **options: Mock(
            raise_for_status=lambda: None,
            json=lambda: {"anomalyScore": 9.9, "flagged": True, "mode": "shadow"}),
    )
    consumer = Mock()
    consumer.publish.return_value.rc = mqtt_inference.mqtt.MQTT_ERR_SUCCESS
    worker = mqtt_inference.Worker(allow_legacy=True, stale_seconds=0, attempts=1)
    for i in range(mqtt_inference.WINDOW_SIZE):
        payload = {
            "deviceId": DEVICE, "patientId": PATIENT,
            "timestamp": (START + timedelta(seconds=i)).isoformat(),
            "valid": True, "quality": "GOOD", "heartRate": 125, "spo2": 93,
        }
        msg = SimpleNamespace(topic=f"smartcare/v1/persisted/{DEVICE}",
                              payload=json.dumps(payload).encode())
        worker.process(consumer, msg.topic, msg.payload)
    # A flagged score is published ONLY as an experimental prediction, with clinicalAlert
    # false, and never to a raw/persisted/rule-event topic.
    for call in consumer.publish.call_args_list:
        topic, raw = call.args[0], call.args[1]
        assert topic == mqtt_inference.PREDICTIONS_TOPIC
        assert json.loads(raw)["clinicalAlert"] is False
    assert consumer.publish.call_count >= 1


def test_rule_detector_is_independent_of_the_ml_path():
    # The rule detector must run with ML disabled: no import of the inference
    # module or the FastAPI app, and no call into the /predict endpoint.
    source = (Path(mqtt_inference.__file__).resolve().parents[2]
              / "detection" / "mqtt_detector.py").read_text(encoding="utf-8")
    assert "mqtt_inference" not in source
    assert "iot.mlops.api" not in source
    assert "/predict" not in source
