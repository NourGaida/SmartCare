"""Private experimental inference API. A failed model leaves liveness available."""

import asyncio
import logging
import os
from contextlib import asynccontextmanager
from itertools import pairwise
from time import perf_counter

import pandas as pd
from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel, ConfigDict, Field, model_validator

from iot.mlops.features import FEATURE_COLUMNS, WINDOW_SIZE, window_features
from iot.mlops.model_artifacts import load_legacy_model, load_release
from iot.mlops.observability import DriftMonitor, Metrics, rss_bytes

LOG = logging.getLogger("smartcare.ml.api")
MAX_DEVICE_ID_LENGTH = 64
MAX_MEASUREMENTS = 128


class PredictLimits:
    def __init__(self, app, max_bytes, max_concurrent):
        self.app = app
        self.max_bytes = max_bytes
        self.max_concurrent = max_concurrent
        self.active = 0

    async def __call__(self, scope, receive, send):
        if (
            scope["type"] != "http"
            or scope["path"] != "/predict"
            or scope["method"] != "POST"
        ):
            return await self.app(scope, receive, send)
        metrics = scope["app"].state.metrics
        started = perf_counter()
        metrics.increment("ml_inference_requests_total")

        async def record(response):
            if response["type"] == "http.response.start":
                succeeded = response["status"] == 200
                metrics.increment(
                    "ml_inference_successes_total"
                    if succeeded
                    else "ml_inference_failures_total"
                )
                metrics.observe("ml_inference_ms", (perf_counter() - started) * 1000)
            await send(response)

        return await self.predict(scope, receive, record)

    async def predict(self, scope, receive, send):
        if self.active >= self.max_concurrent:
            response = JSONResponse(
                {"detail": "Inference capacity reached"},
                status_code=429,
                headers={"Retry-After": "1"},
            )
            return await response(scope, receive, send)

        self.active += 1
        try:
            body = bytearray()
            try:
                async with asyncio.timeout(5):
                    while True:
                        part = await receive()
                        if part["type"] == "http.disconnect":
                            return
                        chunk = part.get("body", b"")
                        if len(chunk) > self.max_bytes - len(body):
                            response = JSONResponse(
                                {"detail": "Request body too large"}, status_code=413
                            )
                            return await response(scope, receive, send)
                        body.extend(chunk)
                        if not part.get("more_body", False):
                            break
            except TimeoutError:
                response = JSONResponse(
                    {"detail": "Request body timeout"}, status_code=408
                )
                return await response(scope, receive, send)

            async def replay():
                return {"type": "http.request", "body": bytes(body), "more_body": False}

            return await self.app(scope, replay, send)
        finally:
            self.active -= 1


def bounded_env(name, default, maximum):
    value = int(os.getenv(name, default))
    if not 1 <= value <= maximum:
        raise ValueError(f"{name} outside allowed range")
    return value


def load_configured_model():
    directory = os.getenv("SMARTCARE_MODEL_BUNDLE")
    if directory:
        return load_release(
            directory,
            os.getenv("SMARTCARE_MODEL_MANIFEST_SHA256"),
            os.getenv("SMARTCARE_MODEL_VERSION"),
        )
    if os.getenv("SMARTCARE_MODEL_VERSION") or os.getenv(
        "SMARTCARE_MODEL_MANIFEST_SHA256"
    ):
        raise ValueError("Pinned model settings require SMARTCARE_MODEL_BUNDLE")
    model = load_legacy_model()
    expected = os.getenv("SMARTCARE_MODEL_SHA256")
    if expected and expected.lower() != model.manifest["artifact_sha256"]:
        raise ValueError("Legacy model pin differs")
    return model


@asynccontextmanager
async def lifespan(application):
    application.state.model = None
    application.state.metrics = Metrics()
    try:
        application.state.model = load_configured_model()
        LOG.info(
            "model_loaded version=%s", application.state.model.manifest["model_version"]
        )
    except Exception as exc:  # noqa: BLE001 - readiness must survive loader and archive errors
        LOG.error("model_unavailable error_type=%s", type(exc).__name__)
    model = application.state.model
    application.state.metrics.set("ml_model_available", int(model is not None))
    for name in ("requests", "successes", "failures", "anomalies", "invalid_windows"):
        application.state.metrics.increment(f"ml_inference_{name}_total", 0)
    application.state.drift = DriftMonitor(
        model.manifest.get("reference", {}) if model else {},
        application.state.metrics,
        max(100, bounded_env("SMARTCARE_ML_DRIFT_SAMPLES", 250, 10000)),
    )
    yield
    application.state.model = None


app = FastAPI(title="SmartCare ML Inference API", version="1.0.0", lifespan=lifespan)
app.add_middleware(
    PredictLimits,
    max_bytes=bounded_env("SMARTCARE_ML_MAX_REQUEST_BYTES", 8192, 65536),
    max_concurrent=bounded_env("SMARTCARE_ML_MAX_CONCURRENCY", 2, 16),
)


@app.exception_handler(RequestValidationError)
async def validation_error_handler(request, exc):
    request.app.state.metrics.increment("ml_inference_invalid_windows_total")
    safe = [
        {k: v for k, v in error.items() if k in ("type", "loc", "msg")}
        for error in exc.errors()
    ]
    return JSONResponse(status_code=422, content={"detail": safe})


class Measurement(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    timestampSeconds: int = Field(ge=0, le=253402300799)
    heartRate: float = Field(ge=30, le=220, allow_inf_nan=False)
    spo2: float = Field(ge=50, le=100, allow_inf_nan=False)


class PredictionRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    deviceId: str = Field(min_length=1, max_length=MAX_DEVICE_ID_LENGTH)
    measurements: list[Measurement] = Field(max_length=MAX_MEASUREMENTS)

    @model_validator(mode="after")
    def validate_window(self):
        if len(self.measurements) != WINDOW_SIZE:
            raise ValueError(f"Exactly {WINDOW_SIZE} measurements are required")
        times = [m.timestampSeconds for m in self.measurements]
        if any(b - a != 1 for a, b in pairwise(times)):
            raise ValueError("Measurements must be consecutive at 1-second intervals")
        return self


def extract_features(measurements):
    return window_features(
        [m.timestampSeconds for m in measurements],
        [m.heartRate for m in measurements],
        [m.spo2 for m in measurements],
    )


def unavailable():
    return JSONResponse(
        {"status": "unavailable", "modelLoaded": False}, status_code=503
    )


@app.get("/health")
def health(request: Request):
    if request.app.state.model is None:
        return unavailable()
    return {"status": "ok", "modelLoaded": True}


@app.get("/health/live")
def live():
    return {"status": "alive"}


@app.get("/health/ready")
def ready(request: Request):
    model = request.app.state.model
    if model is None:
        return unavailable()
    return {
        "status": "ready",
        "modelLoaded": True,
        "modelChecksum": model.manifest["artifact_sha256"],
        "modelVersion": model.manifest["model_version"],
    }


@app.get("/model-info")
def model_info(request: Request):
    model = request.app.state.model
    if model is None:
        return unavailable()
    return {
        "model": "IsolationForest"
        if model.manifest["algorithm"] == "isolation_forest"
        else model.manifest["algorithm"],
        "modelVersion": model.manifest["model_version"],
        "dataset": model.manifest["dataset"],
        "windowSize": WINDOW_SIZE,
        "features": FEATURE_COLUMNS,
        "threshold": model.manifest["threshold"],
        "modelChecksum": model.manifest["artifact_sha256"],
        "mode": "shadow",
        "clinicalValidation": False,
    }


@app.get("/metrics", include_in_schema=False)
def metrics(request: Request):
    state = request.app.state
    state.metrics.set("ml_api_rss_bytes", rss_bytes())
    output = state.metrics.render()
    if state.model:
        version = state.model.manifest["model_version"]
        output += f'# TYPE smartcare_ml_model_info gauge\nsmartcare_ml_model_info{{version="{version}"}} 1\n'
    return Response(output, media_type="text/plain; version=0.0.4")


@app.post("/predict")
def predict(payload: PredictionRequest, request: Request):
    model = request.app.state.model
    if model is None:
        return unavailable()
    feature_values = extract_features(payload.measurements)
    frame = pd.DataFrame([feature_values], columns=FEATURE_COLUMNS)
    score = float(model.scores(frame)[0])
    threshold = model.manifest["threshold"]
    state = request.app.state
    distribution = model.manifest.get("reference", {}).get("score")
    bounds = (
        tuple(distribution["edges"])
        if distribution
        else (-0.5, -0.25, -0.1, 0, 0.1, 0.25, 0.5)
    )
    state.metrics.observe("ml_anomaly_score", score, bounds)
    state.metrics.increment("ml_inference_anomalies_total", int(score >= threshold))
    state.drift.record({**feature_values, "score": score})
    return {
        "deviceId": payload.deviceId,
        "model": "IsolationForest"
        if model.manifest["algorithm"] == "isolation_forest"
        else model.manifest["algorithm"],
        "modelVersion": model.manifest["model_version"],
        "modelChecksum": model.manifest["artifact_sha256"],
        "anomalyScore": score,
        "threshold": threshold,
        "flagged": score >= threshold,
        "mode": "shadow",
        "clinicalAlert": False,
    }
