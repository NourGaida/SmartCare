import json

import mlflow
import numpy as np
import pandas as pd
import pytest
import skops.io
from fastapi.testclient import TestClient
from mlflow import MlflowClient
from sklearn import __version__ as sklearn_version

from iot.mlops import registry
from iot.mlops.api.main import app
from iot.mlops.data_pipeline import write_json
from iot.mlops.experiment import build_pipeline
from iot.mlops.features import FEATURE_COLUMNS, FEATURE_SCHEMA_VERSION, WINDOW_SIZE
from iot.mlops.model_artifacts import ARTIFACT, MANIFEST, MODEL_NAME, digest, load_release


@pytest.fixture
def bundle(tmp_path):
    frame = pd.DataFrame(np.arange(120).reshape(12, 10), columns=FEATURE_COLUMNS)
    pipeline = build_pipeline("isolation_forest", {"n_estimators": 3}, 42).fit(frame)
    skops.io.dump(pipeline, tmp_path / ARTIFACT)
    manifest = {
        "model_name": MODEL_NAME, "model_version": "fixture-1", "algorithm": "isolation_forest",
        "dataset": "synthetic", "dataset_version": "fixture-synthetic", "dataset_checksum": "a" * 64,
        "artifact_sha256": digest(tmp_path / ARTIFACT), "window_size": WINDOW_SIZE,
        "features": FEATURE_COLUMNS, "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "sklearn_version": sklearn_version, "threshold": 0.05, "dataset_validated": True,
        "evaluation": {"f1": 0.80, "latency_p95_ms": 1}, "tracked_tree_dirty": False,
    }
    write_json(tmp_path / MANIFEST, manifest)
    return tmp_path, manifest


@pytest.mark.parametrize("damage", ["artifact", "manifest", "features", "schema", "version", "sklearn"])
def test_rejects_tampered_or_incompatible_model(bundle, damage):
    path, manifest = bundle
    sha = digest(path / MANIFEST)
    serving_version = manifest["model_version"]
    if damage == "artifact":
        (path / ARTIFACT).write_bytes(b"forged")
    elif damage == "manifest":
        (path / MANIFEST).write_text("{}")
    elif damage == "version":
        serving_version = "another-version"
    else:
        key = {"features": "features", "schema": "feature_schema_version", "sklearn": "sklearn_version"}[damage]
        manifest[key] = "invalid"
        write_json(path / MANIFEST, manifest)
        sha = digest(path / MANIFEST)
    with pytest.raises(ValueError):
        load_release(path, sha, serving_version)


def test_pinned_bundle_serves_through_http(bundle, monkeypatch):
    path, manifest = bundle
    monkeypatch.setenv("SMARTCARE_MODEL_BUNDLE", str(path))
    monkeypatch.setenv("SMARTCARE_MODEL_VERSION", manifest["model_version"])
    monkeypatch.setenv("SMARTCARE_MODEL_MANIFEST_SHA256", digest(path / MANIFEST))
    window = [{"timestampSeconds": i, "heartRate": 70, "spo2": 98} for i in range(WINDOW_SIZE)]
    with TestClient(app) as client:
        assert client.get("/health/ready").json()["modelVersion"] == manifest["model_version"]
        result = client.post("/predict", json={"deviceId": "fixture", "measurements": window}).json()
    assert result["modelChecksum"] == manifest["artifact_sha256"]
    assert result["clinicalAlert"] is False
    assert np.isfinite(result["anomalyScore"])


def test_mlflow_registration_validation_and_rollback(bundle, monkeypatch):
    path, manifest = bundle
    previous_uri = mlflow.get_tracking_uri()
    uri = f"sqlite:///{(path / 'registry.db').as_posix()}"
    monkeypatch.setenv("MLFLOW_TRACKING_URI", uri)
    mlflow.set_tracking_uri(uri)
    client = MlflowClient(tracking_uri=uri, registry_uri=uri)
    experiment_id = client.create_experiment("test-registry", artifact_location=(path / "artifacts").as_uri())

    def add_run(number, f1):
        manifest["model_version"] = f"fixture-{number}"
        write_json(path / MANIFEST, manifest)
        with mlflow.start_run(experiment_id=experiment_id) as run:
            mlflow.log_params({"dataset_version": manifest["dataset_version"], "dataset_checksum": manifest["dataset_checksum"]})
            mlflow.log_metric("f1", f1)
            for name in (ARTIFACT, MANIFEST):
                mlflow.log_artifact(str(path / name), "smartcare")
            return run.info.run_id

    gates = path / "gates.json"
    gates.write_text(json.dumps({"allowed_datasets": ["synthetic"], "minimums": {"f1": 0.6},
                                 "maximums": {"latency_p95_ms": 10}, "max_f1_regression": 0.02}))
    try:
        baseline = add_run(0, 0.79)
        incompatible = add_run(1, 0.99)
        first = registry.register(client, add_run(2, 0.80))
        assert first.tags["lifecycle"] == "candidate"
        with pytest.raises(ValueError, match="Validate"):
            registry.select(client, first.version, "champion")
        with pytest.raises(ValueError, match="regression"):
            registry.validate(client, first.version, incompatible, gates)
        registry.validate(client, first.version, baseline, gates)
        registry.select(client, first.version, "champion")
        second = registry.register(client, add_run(3, 0.81))
        registry.validate(client, second.version, baseline, gates)
        registry.select(client, second.version, "challenger")
        registry.select(client, second.version, "champion")
        previous = registry.alias_version(client, "previous-champion")
        assert previous.version == first.version
        registry.select(client, previous.version, "champion")
        output = path / "release"
        pins = registry.export_release(client, first.version, output)
        assert pins["SMARTCARE_MODEL_VERSION"] == "fixture-2"
        assert pins["SMARTCARE_MODEL_MANIFEST_SHA256"] == digest(output / MANIFEST)
        registry.select(client, second.version, "archived")
        assert registry.alias_version(client, "champion").version == first.version
    finally:
        mlflow.set_tracking_uri(previous_uri)
