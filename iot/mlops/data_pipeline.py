"""Prepare checksummed, recording-isolated feature datasets from a committed configuration."""

import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
import pandas as pd

from iot.mlops.acquire_bidmc import bidmc_checksums
from iot.mlops.features import (
    FEATURE_COLUMNS,
    FEATURE_SCHEMA_VERSION,
    WINDOW_SIZE,
    plausibility_mask,
)
from iot.mlops.src.features_real import extract_features
from iot.mlops.src.generate_dataset import generate_dataset
from iot.mlops.src.load_bidmc import load_bidmc

PREPROCESSING_VERSION = "2"
SPLITS = ("train", "validation", "test")
COLUMNS = ("recordingId", "timestampSeconds", "heartRate", "spo2")


def sha256(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write_json(path, data):
    Path(path).write_text(
        json.dumps(data, indent=2, sort_keys=True, allow_nan=False) + "\n",
        encoding="utf-8",
        newline="\n",
    )


def validate(data):
    if not set(COLUMNS).issubset(data) or data.empty:
        raise ValueError("Dataset is empty or missing required columns")
    ids = data["recordingId"]
    if (
        not ids.astype("string")
        .str.fullmatch(r"[A-Za-z0-9_-]{1,64}")
        .fillna(False)
        .all()
    ):
        raise ValueError("Invalid recording identifier")
    times = data["timestampSeconds"].to_numpy(dtype=float)
    if not (
        np.isfinite(times).all()
        and (times >= 0).all()
        and (times == np.floor(times)).all()
    ):
        raise ValueError("Invalid or missing recording timestamp")
    if "label" in data and not data["label"].isin((0, 1)).all():
        raise ValueError("Synthetic labels must be binary and present")
    if (
        "quality" in data
        and not data["quality"].isin(("good", "missing", "invalid")).all()
    ):
        raise ValueError("Unknown quality indicator")
    values = data[["heartRate", "spo2"]]
    numeric = values.apply(pd.to_numeric, errors="coerce")
    if (values.notna() & numeric.isna()).any().any():
        raise ValueError("Physiological columns must contain numeric or missing values")
    data[["heartRate", "spo2"]] = numeric
    duplicate = data.duplicated(["recordingId", "timestampSeconds"])
    if data.duplicated(["recordingId", "timestampSeconds"], keep=False).any():
        unique = data.drop_duplicates(
            subset=[*COLUMNS, *[key for key in ("quality", "label") if key in data]]
        )
        if unique.duplicated(["recordingId", "timestampSeconds"]).any():
            raise ValueError("Conflicting observations at the same recording timestamp")
    return {
        "missing_rows": int(numeric.isna().any(axis=1).sum()),
        "out_of_range_rows": int(
            (
                numeric.notna().all(axis=1)
                & ~plausibility_mask(numeric["heartRate"], numeric["spo2"])
            ).sum()
        ),
        "duplicate_rows": int(duplicate.sum()),
        "non_good_quality_rows": int(data["quality"].ne("good").sum())
        if "quality" in data
        else None,
    }


def split_recordings(data, seed, holdout_fraction):
    if not 0 < holdout_fraction < 0.5:
        raise ValueError("Each holdout fraction must be between zero and one half")
    rng = np.random.default_rng(seed)
    result = {split: [] for split in SPLITS}
    groups = (
        data.groupby("scenario", sort=True) if "scenario" in data else [(None, data)]
    )
    for _, group in groups:
        ids = rng.permutation(sorted(group["recordingId"].unique())).tolist()
        if len(ids) < 3:
            raise ValueError(
                "At least three independent recordings per stratum are required"
            )
        holdout = min((len(ids) - 1) // 2, max(1, round(len(ids) * holdout_fraction)))
        result["validation"].extend(ids[:holdout])
        result["test"].extend(ids[holdout : 2 * holdout])
        result["train"].extend(ids[2 * holdout :])
    assigned = [identifier for ids in result.values() for identifier in ids]
    if len(assigned) != len(set(assigned)) or set(assigned) != set(data["recordingId"]):
        raise ValueError("Recording partitions overlap or omit data")
    return {name: sorted(ids) for name, ids in result.items()}


def prepare(config, output, bidmc_dir=None):
    kind = config["dataset"]
    source_files = {}
    excluded_pre_origin_rows = 0
    if kind == "synthetic":
        data = generate_dataset(config["sessions_per_scenario"], config["seed"])
        data = data.rename(columns={"sessionId": "recordingId"})
        # A fixed seconds representation across pandas versions and datetime resolutions.
        data["timestampSeconds"] = (
            pd.to_datetime(data["acquiredAtUtc"], utc=True)
            .dt.as_unit("s")
            .astype("int64")
        )
    elif kind == "bidmc" and bidmc_dir is not None:
        source_files = {
            p.name: sha256(p) for p in sorted(bidmc_dir.glob("bidmc_*_Numerics.csv"))
        }
        if (
            len(source_files) != config["expected_recordings"]
            or source_files != bidmc_checksums()
        ):
            raise ValueError(
                "BIDMC source files do not match the official checksums for the configured release"
            )
        data = load_bidmc(bidmc_dir)
        # One verified BIDMC recording starts at -1 s, before the time origin.
        pre_origin = data["timestampSeconds"].eq(-1)
        excluded_pre_origin_rows = int(pre_origin.sum())
        data = data.loc[~pre_origin].copy()
    else:
        raise ValueError(
            "Provide a synthetic configuration or a BIDMC configuration with --bidmc-dir"
        )

    quality = validate(data)
    quality["excluded_pre_origin_rows"] = excluded_pre_origin_rows
    partitions = split_recordings(data, config["seed"], config["holdout_fraction"])
    output.mkdir(parents=True, exist_ok=True)
    columns = [
        *COLUMNS,
        *(name for name in ("quality", "label", "scenario") if name in data),
    ]
    raw = output / "measurements.csv"
    data[columns].to_csv(raw, index=False, lineterminator="\n")
    raw_checksum = sha256(raw)
    identity_data = json.dumps(
        [raw_checksum, PREPROCESSING_VERSION, FEATURE_SCHEMA_VERSION, config],
        sort_keys=True,
    )
    identity = hashlib.sha256(identity_data.encode()).hexdigest()[:16]
    manifest = {
        "dataset_version": f"{kind}-{identity}",
        "dataset_checksum": raw_checksum,
        "source_files": source_files,
        "configuration": config,
        "schema": {name: str(data[name].dtype) for name in columns},
        "preprocessing_version": PREPROCESSING_VERSION,
        "feature_schema_version": FEATURE_SCHEMA_VERSION,
        "features": FEATURE_COLUMNS,
        "preprocessing": {
            "window_size": WINDOW_SIZE,
            "step_seconds": 1,
            "interpolate": False,
            "duplicates": "retain first identical observation",
            "label": "window end",
        },
        "sample_count": len(data),
        "quality": quality,
        "splits": {},
    }
    for name, ids in partitions.items():
        subset = data.loc[data["recordingId"].isin(ids)]
        windows = extract_features(subset)
        if windows.empty:
            raise ValueError(f"No valid feature windows in {name}")
        path = output / f"{name}.csv"
        windows.to_csv(path, index=False, lineterminator="\n")
        manifest["splits"][name] = {
            "recordings": ids,
            "measurements": len(subset),
            "windows": len(windows),
            "sha256": sha256(path),
        }
    write_json(output / "dataset-manifest.json", manifest)
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--bidmc-dir", type=Path)
    args = parser.parse_args()
    manifest = prepare(
        json.loads(args.config.read_text(encoding="utf-8")), args.output, args.bidmc_dir
    )
    print(f"{manifest['dataset_version']} | {manifest['sample_count']} measurements")


if __name__ == "__main__":
    main()
