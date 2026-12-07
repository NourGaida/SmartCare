"""Read and verify a pinned SmartCare model and its input/output contract."""

import hashlib
import io
import json
import math
import re
import warnings
from dataclasses import dataclass
from pathlib import Path

import joblib
import numpy as np
import pandas as pd
import skops.io
from sklearn import __version__ as sklearn_version
from sklearn.decomposition import PCA
from sklearn.ensemble import IsolationForest
from sklearn.exceptions import InconsistentVersionWarning
from sklearn.neighbors import LocalOutlierFactor
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.svm import OneClassSVM

from iot.mlops.features import FEATURE_COLUMNS, FEATURE_SCHEMA_VERSION, WINDOW_SIZE

MODEL_NAME = "smartcare-anomaly-detector"
ARTIFACT = "model.skops"
MANIFEST = "model-manifest.json"
LEGACY_PATH = Path(__file__).with_name("models") / "bidmc/isolation_forest_bidmc.joblib"
LEGACY_DIGEST = "c53e2f7ea3c500fc24991131b31223905f8c7e8bb4038110980604099c7bcfae"
ARTIFACT_LIMIT = 32 * 1024 * 1024
MANIFEST_LIMIT = 256 * 1024
TRUSTED_TYPES = {"sklearn.tree._tree.Tree"}
ESTIMATORS = {
    "isolation_forest": IsolationForest,
    "local_outlier_factor": LocalOutlierFactor,
    "one_class_svm": OneClassSVM,
    "linear_autoencoder": PCA,
}


@dataclass(frozen=True)
class Model:
    pipeline: Pipeline
    manifest: dict

    def scores(self, frame):
        if self.manifest["algorithm"] == "linear_autoencoder":
            scaled = self.pipeline[0].transform(frame)
            reduced = self.pipeline[1].transform(scaled)
            recovered = self.pipeline[1].inverse_transform(reduced)
            return np.mean(np.square(scaled - recovered), axis=1)
        return -self.pipeline.decision_function(frame)


def digest(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verified_bytes(path, checksum, limit):
    if not isinstance(checksum, str) or not re.fullmatch(r"[0-9a-f]{64}", checksum):
        raise ValueError("Missing or invalid trusted SHA-256 checksum")
    with path.open("rb") as handle:
        content = handle.read(limit + 1)
    if len(content) > limit or hashlib.sha256(content).hexdigest() != checksum:
        raise ValueError("Model content exceeds the size limit or its checksum differs")
    return content


def validate_estimator(pipeline, algorithm):
    if type(pipeline) is not Pipeline or [name for name, _ in pipeline.steps] != [
        "scaler",
        "model",
    ]:
        raise ValueError("Unexpected model pipeline")
    if type(pipeline[0]) is not StandardScaler or type(
        pipeline[1]
    ) is not ESTIMATORS.get(algorithm):
        raise ValueError("Unexpected model estimator")
    if list(pipeline.feature_names_in_) != FEATURE_COLUMNS:
        raise ValueError("Unexpected model feature order")


def verify_contract(model):
    canonical = pd.DataFrame(
        [[74, 1, 72, 76, 2, 98, 1, 97, 99, 0]], columns=FEATURE_COLUMNS
    )
    scores = model.scores(canonical)
    if scores.shape != (1,) or not math.isfinite(scores[0]):
        raise ValueError("Model inference contract failed")


def load_release(directory, manifest_checksum, version):
    directory = Path(directory)
    manifest = json.loads(
        verified_bytes(directory / MANIFEST, manifest_checksum, MANIFEST_LIMIT)
    )
    if (
        manifest["model_name"] != MODEL_NAME
        or not version
        or not re.fullmatch(r"[a-z0-9_-]{1,96}", version)
        or manifest["model_version"] != version
        or manifest["feature_schema_version"] != FEATURE_SCHEMA_VERSION
        or manifest["features"] != FEATURE_COLUMNS
        or manifest["window_size"] != WINDOW_SIZE
        or manifest["algorithm"] not in ESTIMATORS
        or manifest["sklearn_version"] != sklearn_version
        or not math.isfinite(manifest["threshold"])
    ):
        raise ValueError("Incompatible or unpinned model manifest")
    reference = manifest.get("reference", {})
    if reference and set(reference) != {*FEATURE_COLUMNS, "score"}:
        raise ValueError("Invalid drift reference schema")
    for distribution in reference.values():
        edges, counts = distribution["edges"], distribution["counts"]
        if (
            len(edges) > 20
            or sorted(set(edges)) != edges
            or not all(map(math.isfinite, edges))
            or len(counts) != len(edges) + 1
            or any(type(count) is not int or count < 0 for count in counts)
            or sum(counts) == 0
        ):
            raise ValueError("Invalid drift reference distribution")
    artifact = verified_bytes(
        directory / ARTIFACT, manifest["artifact_sha256"], ARTIFACT_LIMIT
    )
    if set(skops.io.get_untrusted_types(data=artifact)) - TRUSTED_TYPES:
        raise ValueError("Model contains types outside the serving allowlist")
    pipeline = skops.io.loads(artifact, trusted=sorted(TRUSTED_TYPES))
    validate_estimator(pipeline, manifest["algorithm"])
    model = Model(pipeline, manifest)
    verify_contract(model)
    return model


def load_legacy_model(path=LEGACY_PATH):
    """Serve only the previously reviewed, byte-pinned repository BIDMC artifact."""
    content = verified_bytes(Path(path), LEGACY_DIGEST, ARTIFACT_LIMIT)
    with warnings.catch_warnings():
        warnings.simplefilter("error", InconsistentVersionWarning)
        bundle = joblib.load(io.BytesIO(content))
    validate_estimator(bundle["pipeline"], "isolation_forest")
    if bundle["features"] != FEATURE_COLUMNS or bundle["window_size"] != WINDOW_SIZE:
        raise ValueError("Legacy model feature contract changed")
    return Model(
        bundle["pipeline"],
        {
            "algorithm": "isolation_forest",
            "artifact_sha256": LEGACY_DIGEST,
            "dataset": "BIDMC",
            "model_version": f"bidmc-legacy-{LEGACY_DIGEST[:12]}",
            "threshold": float(bundle["threshold"]),
        },
    )
