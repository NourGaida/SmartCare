"""§12 request/model hardening for the experimental inference API."""
import json

import pytest
from fastapi.testclient import TestClient

from iot.mlops.api import main
from iot.mlops.model_artifacts import LEGACY_DIGEST, LEGACY_PATH, digest


@pytest.fixture(scope="module")
def client():
    with TestClient(main.app) as client:
        yield client


@pytest.fixture
def prediction():
    return {
        "deviceId": "sc-ml-validation",
        "measurements": [
            {"timestampSeconds": i, "heartRate": 73 + i, "spo2": 98 - i % 2}
            for i in range(main.WINDOW_SIZE)
        ],
    }


@pytest.mark.parametrize("field", ["heartRate", "spo2"])
@pytest.mark.parametrize("token", ["NaN", "Infinity", "-Infinity"])
def test_non_finite_values_are_rejected(client, prediction, field, token):
    # A standards-compliant client cannot even serialize NaN/Infinity, but a raw
    # client can send the literal tokens (Python's json.loads accepts them on the
    # server). The API must answer 422, never 500 or a prediction.
    prediction["measurements"][0][field] = -98765  # unique sentinel to swap
    body = json.dumps(prediction).replace("-98765", token)
    response = client.post("/predict", content=body,
                           headers={"content-type": "application/json"})
    assert response.status_code == 422
    assert "anomalyScore" not in response.json()


def test_oversized_device_id_is_rejected(client, prediction):
    prediction["deviceId"] = "x" * (main.MAX_DEVICE_ID_LENGTH + 1)
    assert client.post("/predict", json=prediction).status_code == 422


def test_oversized_measurement_list_is_rejected(client, prediction):
    row = prediction["measurements"][0]
    prediction["measurements"] = [dict(row) for _ in range(main.MAX_MEASUREMENTS + 1)]
    response = client.post("/predict", json=prediction)
    assert response.status_code == 422
    assert "anomalyScore" not in response.json()


def test_model_info_exposes_the_artifact_checksum(client):
    info = client.get("/model-info").json()
    assert info["modelChecksum"] == LEGACY_DIGEST
    assert len(info["modelChecksum"]) == 64
    assert info["modelChecksum"] == digest(LEGACY_PATH)


def test_liveness_and_readiness_endpoints(client):
    assert client.get("/health/live").json() == {"status": "alive"}
    ready = client.get("/health/ready").json()
    assert ready["status"] == "ready"
    assert ready["modelLoaded"] is True
    assert ready["modelChecksum"] == LEGACY_DIGEST


def test_unavailable_model_keeps_liveness_without_predicting(monkeypatch, tmp_path, prediction):
    monkeypatch.setenv("SMARTCARE_MODEL_BUNDLE", str(tmp_path))
    monkeypatch.setenv("SMARTCARE_MODEL_VERSION", "bad")
    monkeypatch.setenv("SMARTCARE_MODEL_MANIFEST_SHA256", "a" * 64)
    with TestClient(main.app) as client:
        assert client.get("/health/live").status_code == 200
        assert client.get("/health/ready").status_code == 503
        assert client.get("/model-info").status_code == 503
        assert client.post("/predict", json=prediction).status_code == 503


def test_bounded_request_body_checks_streamed_payloads(client):
    chunks = (part for part in (b" " * 5000, b" " * 5000))
    response = client.post("/predict", content=chunks, headers={"content-type": "application/json"})
    assert response.status_code == 413
