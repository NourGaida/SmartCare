"""Train and evaluate SmartCare anomaly scorers against manifested datasets."""

import argparse
import json
import os
import subprocess
import threading
from datetime import UTC, datetime
from importlib.metadata import version
from pathlib import Path
from time import perf_counter, process_time

import matplotlib
import numpy as np
import pandas as pd
import psutil
import skops.io
from matplotlib import pyplot as plt
from sklearn.decomposition import PCA
from sklearn.ensemble import IsolationForest
from sklearn.metrics import (
    average_precision_score,
    confusion_matrix,
    precision_recall_curve,
    roc_auc_score,
)
from sklearn.neighbors import LocalOutlierFactor
from sklearn.pipeline import Pipeline
from sklearn.preprocessing import StandardScaler
from sklearn.svm import OneClassSVM
from threadpoolctl import threadpool_limits

from iot.detection.duration_detector import DurationDetector
from iot.mlops.data_pipeline import SPLITS, sha256, write_json
from iot.mlops.features import FEATURE_COLUMNS, FEATURE_SCHEMA_VERSION, WINDOW_SIZE
from iot.mlops.model_artifacts import (
    ARTIFACT,
    ESTIMATORS,
    MANIFEST,
    MODEL_NAME,
    Model,
    load_release,
)

matplotlib.use("Agg")

CONFIG = Path(__file__).with_name("config") / "experiment.json"
PACKAGES = (
    "numpy",
    "pandas",
    "scipy",
    "scikit-learn",
    "skops",
    "psutil",
    "mlflow",
    "matplotlib",
)
CONTRACT = {
    "input": {
        "deviceId": "string",
        "measurements": WINDOW_SIZE,
        "measurement_fields": ["timestampSeconds", "heartRate", "spo2"],
        "cadence_seconds": 1,
    },
    "output": {
        "anomalyScore": "finite float",
        "threshold": "finite float",
        "flagged": "boolean",
        "mode": "shadow",
        "clinicalAlert": False,
    },
}


def git_provenance():
    def git(*args):
        return subprocess.check_output(["git", *args], text=True).strip()

    return {
        "git_commit": git("rev-parse", "HEAD"),
        "tracked_tree_dirty": bool(git("status", "--porcelain", "-uno")),
    }


def load_dataset(directory):
    manifest = json.loads(
        (directory / "dataset-manifest.json").read_text(encoding="utf-8")
    )
    if (
        manifest["features"] != FEATURE_COLUMNS
        or manifest["feature_schema_version"] != FEATURE_SCHEMA_VERSION
    ):
        raise ValueError("Unsupported dataset feature schema")
    if sha256(directory / "measurements.csv") != manifest["dataset_checksum"]:
        raise ValueError("Measurement checksum mismatch")
    loaded = {}
    assigned = set()
    for name in SPLITS:
        split = manifest["splits"][name]
        ids = set(split["recordings"])
        path = directory / f"{name}.csv"
        if assigned & ids or sha256(path) != split["sha256"]:
            raise ValueError(f"Recording leakage or checksum mismatch in {name}")
        assigned.update(ids)
        frame = pd.read_csv(path)
        if (
            len(frame) != split["windows"]
            or not set(frame.recordingId) <= ids
            or frame.duplicated(["recordingId", "timestampSeconds"]).any()
            or not np.isfinite(frame[FEATURE_COLUMNS].to_numpy()).all()
        ):
            raise ValueError(f"Invalid features in {name}")
        loaded[name] = frame
    return manifest, loaded


def threshold_for(scores, labels, quantile):
    if labels is None:
        return float(np.quantile(scores, quantile)), None
    if np.unique(labels).size != 2:
        raise ValueError("Labelled validation data requires both classes")
    precision, recall, thresholds = precision_recall_curve(labels, scores)
    p, r = precision[:-1], recall[:-1]
    f1 = np.divide(2 * p * r, p + r, out=np.zeros_like(p), where=p + r > 0)
    return float(thresholds[np.flatnonzero(f1 == f1.max())[-1]]), float(f1.max())


def build_pipeline(algorithm, params, seed):
    match algorithm:
        case "isolation_forest":
            estimator = IsolationForest(random_state=seed, n_jobs=1, **params)
        case "local_outlier_factor":
            estimator = LocalOutlierFactor(
                novelty=True, algorithm="brute", n_jobs=1, **params
            )
        case "one_class_svm":
            estimator = OneClassSVM(**params)
        case "linear_autoencoder":
            estimator = PCA(svd_solver="full", **params)
        case _:
            raise ValueError(f"Unknown model algorithm: {algorithm}")
    return Pipeline([("scaler", StandardScaler()), ("model", estimator)])


def fit_candidate(
    algorithm, configurations, training, validation, labels, seed, quantile
):
    best = None
    for params in configurations if labels is not None else configurations[:1]:
        pipeline = build_pipeline(algorithm, params, seed).fit(training)
        model = Model(pipeline, {"algorithm": algorithm})
        threshold, validation_f1 = threshold_for(
            model.scores(validation), labels, quantile
        )
        if best is None or (validation_f1 is not None and validation_f1 > best[3]):
            best = model, params, threshold, validation_f1
    return best


def rule_scores(measurements, windows):
    result = {}
    latency = []
    detector = DurationDetector()
    rows = measurements.loc[measurements.recordingId.isin(windows.recordingId.unique())]
    for recording, group in rows.groupby("recordingId"):
        group = group.sort_values("timestampSeconds").drop_duplicates(
            "timestampSeconds"
        )
        start = int(group.timestampSeconds.iloc[0])
        for row in group.itertuples(index=False):
            timestamp = int(row.timestampSeconds)
            quality = getattr(row, "quality", "good")
            valid = (
                quality == "good"
                and np.isfinite(row.heartRate)
                and np.isfinite(row.spo2)
                and 1 <= row.heartRate <= 300
                and 0 <= row.spo2 <= 100
                and int(row.heartRate) == row.heartRate
                and int(row.spo2) == row.spo2
            )
            measurement = {
                "deviceId": str(recording),
                "bootId": str(recording),
                "sequence": timestamp - start + 1,
                "acquiredAtUtc": datetime.fromtimestamp(timestamp, UTC).isoformat(),
                "quality": "good" if valid else "invalid",
                "heartRate": int(row.heartRate) if valid else None,
                "spo2": int(row.spo2) if valid else None,
            }
            started = perf_counter()
            outcome = detector.detect(measurement)
            latency.append((perf_counter() - started) * 1000)
            result[recording, timestamp] = int(outcome.status == "SUSTAINED_ANOMALY")
    return np.array(
        [
            result[row.recordingId, row.timestampSeconds]
            for row in windows.itertuples(index=False)
        ]
    ), latency


def safe_ratio(numerator, denominator):
    return float(numerator / denominator) if denominator else 0.0


def evaluate(windows, scores, threshold, *, ranked):
    flags = scores >= threshold
    metrics = {
        "windows": len(scores),
        "anomaly_rate": float(flags.mean()),
        "score_p50": float(np.median(scores)),
        "score_p95": float(np.quantile(scores, 0.95)),
    }
    if "label" not in windows:
        return metrics
    labels = windows.label.to_numpy()
    tn, fp, fn, tp = confusion_matrix(labels, flags, labels=[0, 1]).ravel()
    metrics.update(
        precision=safe_ratio(tp, tp + fp),
        recall=safe_ratio(tp, tp + fn),
        f1=safe_ratio(2 * tp, 2 * tp + fp + fn),
        specificity=safe_ratio(tn, tn + fp),
        false_positive_rate=safe_ratio(fp, fp + tn),
        false_negative_rate=safe_ratio(fn, fn + tp),
        tn=int(tn),
        fp=int(fp),
        fn=int(fn),
        tp=int(tp),
    )
    if ranked and np.unique(labels).size == 2:
        metrics.update(
            roc_auc=float(roc_auc_score(labels, scores)),
            pr_auc=float(average_precision_score(labels, scores)),
        )

    false_alarms, episodes, detected, delays = 0, 0, 0, []
    annotated = windows.assign(_flag=flags)
    for _, recording in annotated.groupby("recordingId"):
        recording = recording.sort_values("timestampSeconds")
        segments = (
            recording.timestampSeconds.diff().ne(1)
            | recording.label.ne(recording.label.shift())
        ).cumsum()
        for _, segment in recording.groupby(segments):
            if segment.label.iloc[0] == 0:
                false_alarms += int(
                    (segment._flag & ~segment._flag.shift(fill_value=False)).sum()
                )
            else:
                episodes += 1
                hits = segment.loc[segment._flag, "timestampSeconds"]
                detected += int(not hits.empty)
                if len(segment) >= 5 and not hits.empty:
                    delays.append(int(hits.iloc[0] - segment.timestampSeconds.iloc[0]))
    if tn + fp:
        metrics["false_alarms_per_hour"] = 3600 * false_alarms / (tn + fp)
    if episodes:
        metrics.update(event_detection_rate=detected / episodes, events=episodes)
    if delays:
        metrics["mean_sustained_detection_delay_seconds"] = float(np.mean(delays))
    return metrics


def reference_distribution(values):
    edges = sorted(
        {float(edge) for edge in np.quantile(values, np.arange(0.1, 1.0, 0.1))}
    )
    counts = np.histogram(values, bins=[-np.inf, *edges, np.inf])[0]
    return {"edges": edges, "counts": counts.tolist()}


def latency_metrics(elapsed, cpu):
    return {
        "latency_mean_ms": float(np.mean(elapsed)),
        "latency_p50_ms": float(np.percentile(elapsed, 50)),
        "latency_p95_ms": float(np.percentile(elapsed, 95)),
        "latency_p99_ms": float(np.percentile(elapsed, 99)),
        "inference_cpu_seconds": cpu,
        "benchmark_iterations": len(elapsed),
    }


def benchmark(model, test, repetitions):
    samples = [
        test.iloc[[index % len(test)]] for index in range(min(len(test), repetitions))
    ]
    model.scores(samples[0])
    elapsed, cpu_start = [], process_time()
    for index in range(repetitions):
        started = perf_counter()
        model.scores(samples[index % len(samples)])
        elapsed.append((perf_counter() - started) * 1000)
    cpu = process_time() - cpu_start
    return {
        **latency_metrics(elapsed, cpu),
        "inference_cpu_percent_one_core": 100_000 * cpu / sum(elapsed),
    }


def plot_evaluation(path, name, metrics, scores, threshold):
    figure, axes = plt.subplots(
        1, 2 if "tn" in metrics else 1, figsize=(9, 3.8), squeeze=False
    )
    axis = axes[0, 0]
    axis.hist(scores, bins=24)
    axis.axvline(threshold, color="darkred", label="Decision threshold")
    axis.set(xlabel="Anomaly score", ylabel="Test windows", title=name)
    axis.legend()
    if "tn" in metrics:
        matrix = [[metrics["tn"], metrics["fp"]], [metrics["fn"], metrics["tp"]]]
        axis = axes[0, 1]
        axis.imshow(matrix, cmap="Blues", alpha=0.55)
        for i, row in enumerate(matrix):
            for j, count in enumerate(row):
                axis.text(j, i, count, ha="center", va="center")
        axis.set(
            xticks=[0, 1],
            yticks=[0, 1],
            xlabel="Predicted",
            ylabel="Reference",
            title="Confusion matrix",
        )
    figure.tight_layout()
    figure.savefig(path, dpi=130)
    plt.close(figure)


def track(output, algorithm, provenance, metrics, manifest, tracking_uri):
    import mlflow

    mlflow.set_tracking_uri(tracking_uri)
    mlflow.set_experiment(f"SmartCare anomaly detection · {provenance['dataset']}")
    with mlflow.start_run(run_name=algorithm) as run:
        mlflow.log_params(provenance)
        mlflow.set_tags(
            {"mode": "shadow", "lifecycle": "candidate" if manifest else "baseline"}
        )
        mlflow.log_metrics(metrics)
        for name in (
            "dataset-manifest.json",
            "evaluation.json",
            "evaluation.png",
            "input-output-contract.json",
        ):
            mlflow.log_artifact(str(output / name), artifact_path="smartcare")
        if manifest:
            mlflow.log_artifact(str(output / ARTIFACT), artifact_path="smartcare")
            mlflow.log_artifact(str(output / MANIFEST), artifact_path="smartcare")
        return run.info.run_id


def run_experiment(dataset, output, configuration, algorithm, tracking_uri):
    data, splits = load_dataset(dataset)
    test, validation, train = (splits[name] for name in ("test", "validation", "train"))
    labelled = "label" in train
    if any(("label" in frame) != labelled for frame in (test, validation)):
        raise ValueError("Inconsistent label availability")
    x_train = (
        train.loc[train.label == 0, FEATURE_COLUMNS]
        if labelled
        else train[FEATURE_COLUMNS]
    )
    x_val, x_test = validation[FEATURE_COLUMNS], test[FEATURE_COLUMNS]
    seed = configuration["seed"]
    kind = data["configuration"]["dataset"]
    output.mkdir(parents=True, exist_ok=False)

    process = psutil.Process()
    rss_start = process.memory_info().rss
    peak = [rss_start]
    stop = threading.Event()

    def sample_memory():
        while not stop.wait(0.005):
            peak[0] = max(peak[0], process.memory_info().rss)

    sampler = threading.Thread(target=sample_memory, daemon=True)
    sampler.start()
    model, manifest = None, None
    val_f1 = None
    try:
        with threadpool_limits(limits=1):
            started = perf_counter()
            if algorithm == "rule":
                params = {
                    "required_consecutive": 3,
                    "required_duration_seconds": 10,
                    "max_gap_seconds": 3,
                }
                threshold = 0.5
                training_seconds = 0.0
                cpu_started = process_time()
                scores, elapsed = rule_scores(
                    pd.read_csv(dataset / "measurements.csv"), test
                )
                benchmark_metrics = latency_metrics(
                    elapsed, process_time() - cpu_started
                )
            else:
                model, params, threshold, val_f1 = fit_candidate(
                    algorithm,
                    configuration["candidates"][algorithm],
                    x_train,
                    x_val,
                    validation.label if labelled else None,
                    seed,
                    configuration["unlabelled_validation_quantile"],
                )
                training_seconds = perf_counter() - started
                scores = model.scores(x_test)
                benchmark_metrics = benchmark(
                    model, x_test, configuration["benchmark_iterations"]
                )
                skops.io.dump(model.pipeline, output / ARTIFACT)
                benchmark_metrics["artifact_bytes"] = (output / ARTIFACT).stat().st_size
    finally:
        stop.set()
        sampler.join()
    metrics = evaluate(test, scores, threshold, ranked=model is not None)
    metrics.update(
        benchmark_metrics,
        training_seconds=training_seconds,
        peak_rss_mib=max(peak[0], process.memory_info().rss) / 2**20,
        starting_rss_mib=rss_start / 2**20,
    )
    if val_f1 is not None:
        metrics["validation_f1"] = val_f1

    provenance = {
        **git_provenance(),
        "algorithm": algorithm,
        "seed": seed,
        "dataset": kind,
        "dataset_version": data["dataset_version"],
        "dataset_checksum": data["dataset_checksum"],
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "preprocessing_version": data["preprocessing_version"],
        "hyperparameters": json.dumps(params, sort_keys=True),
        "decision_threshold": threshold,
        "threshold_method": "fixed_duration_rule"
        if model is None
        else ("validation_f1" if labelled else "validation_score_quantile"),
        **{f"dep.{name}": version(name) for name in PACKAGES},
    }
    if model:
        checksum = sha256(output / ARTIFACT)
        manifest = {
            **provenance,
            "model_name": MODEL_NAME,
            "model_version": f"{kind}-{algorithm}-{checksum[:16]}",
            "threshold": threshold,
            "artifact_sha256": checksum,
            "sklearn_version": version("scikit-learn"),
            "features": FEATURE_COLUMNS,
            "window_size": WINDOW_SIZE,
            "contract": CONTRACT,
            "dataset_validated": True,
            "evaluation": metrics,
            "reference": {
                **{
                    column: reference_distribution(x_train[column])
                    for column in FEATURE_COLUMNS
                },
                "score": reference_distribution(model.scores(x_train)),
            },
        }
        write_json(output / MANIFEST, manifest)
        loaded = load_release(
            output, sha256(output / MANIFEST), manifest["model_version"]
        )
        np.testing.assert_allclose(
            loaded.scores(x_test.iloc[:8]), scores[:8], rtol=1e-9, atol=1e-11
        )
    write_json(output / "dataset-manifest.json", data)
    write_json(
        output / "evaluation.json", {"provenance": provenance, "metrics": metrics}
    )
    write_json(output / "input-output-contract.json", CONTRACT)
    plot_evaluation(output / "evaluation.png", algorithm, metrics, scores, threshold)
    run_id = track(output, algorithm, provenance, metrics, manifest, tracking_uri)
    print(f"{kind}/{algorithm}: MLflow run {run_id}")
    return metrics


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dataset", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--config", type=Path, default=CONFIG)
    parser.add_argument(
        "--algorithm", choices=[*ESTIMATORS, "rule", "all"], default="all"
    )
    parser.add_argument("--tracking-uri", default=os.getenv("MLFLOW_TRACKING_URI"))
    args = parser.parse_args()
    configuration = json.loads(args.config.read_text(encoding="utf-8"))
    tracking = (
        args.tracking_uri
        or f"sqlite:///{(args.output.resolve() / 'mlflow.db').as_posix()}"
    )
    algorithms = [*ESTIMATORS, "rule"] if args.algorithm == "all" else [args.algorithm]
    for algorithm in algorithms:
        run_experiment(
            args.dataset, args.output / algorithm, configuration, algorithm, tracking
        )


if __name__ == "__main__":
    main()
