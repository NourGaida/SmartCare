"""§12 request/model hardening for the experimental inference API."""
import json

import pytest
from fastapi.testclient import TestClient

from iot.mlops.api import main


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
            for i in range(main.window_size)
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
    assert info["modelChecksum"] == main.model_checksum
    assert len(info["modelChecksum"]) == 64
    assert info["modelChecksum"] == main.file_sha256(main.MODEL_PATH)


def test_liveness_and_readiness_endpoints(client):
    assert client.get("/health/live").json() == {"status": "alive"}
    ready = client.get("/health/ready").json()
    assert ready["status"] == "ready"
    assert ready["modelLoaded"] is True
    assert ready["modelChecksum"] == main.model_checksum
