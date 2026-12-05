from pathlib import Path
import hashlib
import os
import warnings

import joblib
import numpy as np
import pandas as pd
from fastapi import FastAPI
from fastapi.encoders import jsonable_encoder
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field, model_validator
from sklearn.exceptions import InconsistentVersionWarning

ROOT = Path(__file__).resolve().parents[1]
MODEL_PATH = ROOT / "models" / "bidmc" / "isolation_forest_bidmc.joblib"

# Bound untrusted input so a malformed request cannot allocate unbounded memory.
MAX_DEVICE_ID_LENGTH = 64
MAX_MEASUREMENTS = 128

app = FastAPI(
    title="SmartCare ML Inference API",
    version="1.0.0",
    description="Experimental anomaly detection on physiological measurements",
)


@app.exception_handler(RequestValidationError)
async def validation_error_handler(request, exc):
    # A rejected non-finite value (NaN/Infinity) must not be echoed back: the raw
    # input would make the 422 body itself fail to serialize and surface as a 500.
    # Keep type/loc/msg (what a client needs) and drop the un-serialisable payload.
    safe = [{k: v for k, v in dict(err).items() if k not in ("input", "ctx")}
            for err in exc.errors()]
    return JSONResponse(status_code=422, content=jsonable_encoder({"detail": safe}))


def file_sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 16), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_model(path):
    # Reject an artifact built against a different scikit-learn version.
    with warnings.catch_warnings():
        warnings.simplefilter("error", InconsistentVersionWarning)
        return joblib.load(path)


# Load the local trained model bundle once at startup, pinned by content hash.
model_checksum = file_sha256(MODEL_PATH)
_expected_checksum = os.getenv("SMARTCARE_MODEL_SHA256")
if _expected_checksum and _expected_checksum.lower() != model_checksum:
    raise RuntimeError(
        "Model checksum mismatch: refusing to serve an artifact that is not the "
        "approved release (set SMARTCARE_MODEL_SHA256 to the approved digest)."
    )
bundle = load_model(MODEL_PATH)
pipeline = bundle["pipeline"]
features = bundle["features"]
threshold = float(bundle["threshold"])
window_size = int(bundle["window_size"])


class Measurement(BaseModel):
    timestampSeconds: int = Field(ge=0)
    # allow_inf_nan=False makes NaN/Infinity an explicit 422 rather than a 500 downstream.
    heartRate: float = Field(ge=30, le=220, allow_inf_nan=False)
    spo2: float = Field(ge=50, le=100, allow_inf_nan=False)


class PredictionRequest(BaseModel):
    deviceId: str = Field(min_length=1, max_length=MAX_DEVICE_ID_LENGTH)
    measurements: list[Measurement] = Field(max_length=MAX_MEASUREMENTS)

    @model_validator(mode="after")
    def validate_window(self):
        if len(self.measurements) != window_size:
            raise ValueError(
                f"Exactly {window_size} measurements are required"
            )

        times = [m.timestampSeconds for m in self.measurements]

        if any(b - a != 1 for a, b in zip(times, times[1:])):
            raise ValueError(
                "Measurements must be consecutive at 1-second intervals"
            )

        return self


def extract_features(measurements):
    hr = np.array([m.heartRate for m in measurements])
    spo2 = np.array([m.spo2 for m in measurements])

    return {
        "hr_mean": float(np.mean(hr)),
        "hr_std": float(np.std(hr)),
        "hr_min": float(np.min(hr)),
        "hr_max": float(np.max(hr)),
        "hr_delta": float(hr[-1] - hr[0]),
        "spo2_mean": float(np.mean(spo2)),
        "spo2_std": float(np.std(spo2)),
        "spo2_min": float(np.min(spo2)),
        "spo2_max": float(np.max(spo2)),
        "spo2_delta": float(spo2[-1] - spo2[0]),
    }


@app.get("/health")
def health():
    return {
        "status": "ok",
        "modelLoaded": True,
    }


@app.get("/health/live")
def live():
    # Liveness: the process is up and serving; says nothing about the model.
    return {"status": "alive"}


@app.get("/health/ready")
def ready():
    # Readiness: the approved model artifact is loaded and ready to score.
    return {"status": "ready", "modelLoaded": True, "modelChecksum": model_checksum}


@app.get("/model-info")
def model_info():
    return {
        "model": "IsolationForest",
        "dataset": bundle["dataset"],
        "windowSize": window_size,
        "features": features,
        "threshold": threshold,
        "modelChecksum": model_checksum,
        "mode": "shadow",
        "clinicalValidation": False,
    }


@app.post("/predict")
def predict(request: PredictionRequest):
    feature_values = extract_features(request.measurements)

    X = pd.DataFrame([feature_values], columns=features)

    score = float(-pipeline.decision_function(X)[0])
    flagged = bool(score >= threshold)

    return {
        "deviceId": request.deviceId,
        "model": "IsolationForest",
        "modelChecksum": model_checksum,
        "anomalyScore": score,
        "threshold": threshold,
        "flagged": flagged,
        "mode": "shadow",
        "clinicalAlert": False,
    }
