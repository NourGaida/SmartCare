"""Record candidates and explicitly validate, select and export model versions in MLflow."""

import argparse
import json
import math
import os
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory

from mlflow import MlflowClient
from mlflow.exceptions import MlflowException

from iot.mlops.model_artifacts import (
    ARTIFACT,
    MANIFEST,
    MODEL_NAME,
    digest,
    load_release,
)

LIFECYCLE = ("candidate", "validated", "champion", "challenger", "archived")


def check_gates(manifest, baseline, gates):
    metrics = manifest["evaluation"]
    if (
        manifest["dataset_validated"] is not True
        or manifest["tracked_tree_dirty"] is not False
    ):
        raise ValueError(
            "Gate failed: dataset validation and clean Git provenance required"
        )
    if (
        baseline.info.status != "FINISHED"
        or baseline.data.params.get("dataset_version") != manifest["dataset_version"]
        or baseline.data.params.get("dataset_checksum") != manifest["dataset_checksum"]
    ):
        raise ValueError(
            "Gate failed: baseline must use the same dataset and partitions"
        )
    if manifest["dataset"] not in gates["allowed_datasets"]:
        raise ValueError("Gate failed: dataset outside approval policy")
    baseline_algorithm = gates.get("baseline_algorithm")
    if (
        baseline_algorithm
        and baseline.data.params.get("algorithm") != baseline_algorithm
    ):
        raise ValueError("Gate failed: configured baseline algorithm required")
    for metric, bound in gates["minimums"].items():
        if (
            metric not in metrics
            or not math.isfinite(metrics[metric])
            or metrics[metric] < bound
        ):
            raise ValueError(f"Gate failed: minimum {metric}")
    for metric, bound in gates["maximums"].items():
        if (
            metric not in metrics
            or not math.isfinite(metrics[metric])
            or metrics[metric] > bound
        ):
            raise ValueError(f"Gate failed: maximum {metric}")
    baseline_f1 = baseline.data.metrics.get("f1")
    if (
        baseline_f1 is None
        or not math.isfinite(baseline_f1)
        or (metrics["f1"] + gates["max_f1_regression"] < baseline_f1)
    ):
        raise ValueError("Gate failed: F1 regression or missing baseline outcome")


def verified_bundle(client, run_id, temp):
    location = Path(client.download_artifacts(run_id, "smartcare", temp))
    manifest_path = location / MANIFEST
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest_sha = digest(manifest_path)
    model = load_release(location, manifest_sha, manifest["model_version"])
    return location, model.manifest, manifest_sha


def register(client, run_id):
    run = client.get_run(run_id)
    if run.info.status != "FINISHED":
        raise ValueError("Only completed runs can be registered")
    with TemporaryDirectory() as temp:
        _, manifest, manifest_sha = verified_bundle(client, run_id, temp)
    try:
        client.create_registered_model(MODEL_NAME)
    except MlflowException as exc:
        if exc.error_code != "RESOURCE_ALREADY_EXISTS":
            raise
    existing = [
        entry
        for entry in client.search_model_versions(f"name = '{MODEL_NAME}'")
        if entry.run_id == run_id
    ]
    if existing:
        if existing[0].tags.get("manifest_sha256") != manifest_sha:
            raise ValueError(
                "Registered run manifest differs from the current artifact"
            )
        return existing[0]
    model = client.create_model_version(
        MODEL_NAME,
        f"runs:/{run_id}/smartcare",
        run_id,
        tags={
            "lifecycle": "candidate",
            "manifest_sha256": manifest_sha,
            "release_version": manifest["model_version"],
        },
    )
    client.set_registered_model_alias(MODEL_NAME, "candidate", model.version)
    return model


def registered_bundle(client, entry, temp):
    directory, manifest, checksum = verified_bundle(client, entry.run_id, temp)
    if checksum != entry.tags.get("manifest_sha256") or manifest[
        "model_version"
    ] != entry.tags.get("release_version"):
        raise ValueError("Registry artifact differs from the registered digest")
    return directory, manifest, checksum


def validate(client, number, baseline_run, gates_path):
    entry = client.get_model_version(MODEL_NAME, number)
    gate_bytes = gates_path.read_bytes()
    with TemporaryDirectory() as temp:
        _, manifest, _ = registered_bundle(client, entry, temp)
    check_gates(manifest, client.get_run(baseline_run), json.loads(gate_bytes))
    client.set_model_version_tag(
        MODEL_NAME, number, "validation_policy_sha256", digest(gates_path)
    )
    client.set_model_version_tag(MODEL_NAME, number, "baseline_run", baseline_run)
    if entry.tags.get("lifecycle") in {"candidate", "archived"}:
        client.set_model_version_tag(MODEL_NAME, number, "lifecycle", "validated")
    client.set_registered_model_alias(MODEL_NAME, "validated", number)


def alias_version(client, alias):
    number = client.get_registered_model(MODEL_NAME).aliases.get(alias)
    return client.get_model_version(MODEL_NAME, number) if number is not None else None


def select(client, number, lifecycle):
    entry = client.get_model_version(MODEL_NAME, number)
    champion = alias_version(client, "champion")
    challenger = alias_version(client, "challenger")
    if lifecycle == "archived":
        if champion and champion.version == entry.version:
            raise ValueError(
                "Select a replacement champion before archiving the current one"
            )
        for alias in ("challenger", "validated", "candidate"):
            alias_entry = alias_version(client, alias)
            if alias_entry and alias_entry.version == entry.version:
                client.delete_registered_model_alias(MODEL_NAME, alias)
    else:
        if lifecycle not in {"champion", "challenger"}:
            raise ValueError("Selection requires a champion or challenger alias")
        if not entry.tags.get("validation_policy_sha256") or entry.tags.get(
            "lifecycle"
        ) not in {"validated", "champion", "challenger"}:
            raise ValueError("Validate this model before selecting it")
        with TemporaryDirectory() as temp:
            registered_bundle(client, entry, temp)
        if lifecycle == "challenger" and champion and champion.version == entry.version:
            raise ValueError("The champion cannot also be the challenger")
        previous = champion if lifecycle == "champion" else challenger
        if previous and previous.version != entry.version:
            if lifecycle == "champion":
                client.set_registered_model_alias(
                    MODEL_NAME, "previous-champion", previous.version
                )
            client.set_model_version_tag(
                MODEL_NAME, previous.version, "lifecycle", "validated"
            )
        client.set_registered_model_alias(MODEL_NAME, lifecycle, entry.version)
        if (
            lifecycle == "champion"
            and challenger
            and challenger.version == entry.version
        ):
            client.delete_registered_model_alias(MODEL_NAME, "challenger")
    client.set_model_version_tag(MODEL_NAME, entry.version, "lifecycle", lifecycle)


def export_release(client, number, output):
    entry = client.get_model_version(MODEL_NAME, number)
    if entry.tags.get("lifecycle") not in {"validated", "champion", "challenger"}:
        raise ValueError("Only validated model versions can be exported for serving")
    with TemporaryDirectory() as temp:
        location, manifest, checksum = registered_bundle(client, entry, temp)
        output.mkdir(parents=True, exist_ok=False)
        for filename in (ARTIFACT, MANIFEST):
            shutil.copyfile(location / filename, output / filename)
    return {
        "SMARTCARE_MODEL_VERSION": manifest["model_version"],
        "SMARTCARE_MODEL_MANIFEST_SHA256": checksum,
    }


def compare(client, experiment_name):
    experiment = client.get_experiment_by_name(experiment_name)
    if experiment is None:
        raise ValueError("Unknown experiment")
    runs = client.search_runs(
        [experiment.experiment_id], filter_string="attributes.status = 'FINISHED'"
    )
    return [
        {
            "run_id": run.info.run_id,
            "algorithm": run.data.params.get("algorithm"),
            "dataset_version": run.data.params.get("dataset_version"),
            "metrics": run.data.metrics,
        }
        for run in runs
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--tracking-uri",
        default=os.getenv("MLFLOW_TRACKING_URI"),
        required="MLFLOW_TRACKING_URI" not in os.environ,
    )
    actions = parser.add_subparsers(dest="action", required=True)
    actions.add_parser("register").add_argument("run_id")
    validate_cli = actions.add_parser("validate")
    validate_cli.add_argument("version")
    validate_cli.add_argument("--baseline-run", required=True)
    validate_cli.add_argument("--gates", type=Path, required=True)
    select_cli = actions.add_parser("select")
    select_cli.add_argument("version")
    select_cli.add_argument("lifecycle", choices=LIFECYCLE[2:])
    actions.add_parser("rollback")
    export_cli = actions.add_parser("export")
    export_cli.add_argument("version")
    export_cli.add_argument("output", type=Path)
    actions.add_parser("compare").add_argument("experiment")
    args = parser.parse_args()
    client = MlflowClient(
        tracking_uri=args.tracking_uri, registry_uri=args.tracking_uri
    )
    match args.action:
        case "register":
            print(register(client, args.run_id).version)
        case "validate":
            validate(client, args.version, args.baseline_run, args.gates)
        case "select":
            select(client, args.version, args.lifecycle)
        case "rollback":
            previous = alias_version(client, "previous-champion")
            if previous is None:
                raise ValueError("No previous champion")
            select(client, previous.version, "champion")
            print(previous.version)
        case "export":
            for key, value in export_release(client, args.version, args.output).items():
                print(f"{key}={value}")
        case "compare":
            print(json.dumps(compare(client, args.experiment), indent=2))


if __name__ == "__main__":
    main()
