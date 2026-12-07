import json
from itertools import combinations
from pathlib import Path

import pandas as pd
import pytest

from iot.mlops.data_pipeline import SPLITS, prepare, sha256, validate
from iot.mlops.features import FEATURE_COLUMNS, window_features
from iot.mlops.src.features_real import extract_features


def test_manifest_is_reproducible_and_partitions_isolate_recordings(tmp_path):
    config = json.loads((Path(__file__).parents[1] / "config/synthetic.json").read_text())
    config["sessions_per_scenario"] = 3
    first, second = tmp_path / "first", tmp_path / "second"
    manifest = prepare(config, first)
    assert manifest == prepare(config, second)
    assert manifest["dataset_checksum"] == sha256(first / "measurements.csv")
    for left, right in combinations(SPLITS, 2):
        assert set(manifest["splits"][left]["recordings"]).isdisjoint(manifest["splits"][right]["recordings"])
    for name, split in manifest["splits"].items():
        path = first / f"{name}.csv"
        rows = pd.read_csv(path)
        assert split["sha256"] == sha256(path)
        assert len(rows) == split["windows"]
        assert set(rows.recordingId) <= set(split["recordings"])
        assert rows[FEATURE_COLUMNS].notna().all().all()


@pytest.fixture
def recording():
    return pd.DataFrame({"recordingId": "example", "timestampSeconds": list(range(10)),
                         "heartRate": 76.0, "spo2": 98.0, "quality": "good"})


@pytest.mark.parametrize(("column", "value"), [("timestampSeconds", -1), ("quality", "unknown"),
                                               ("recordingId", " "), ("spo2", "bad value")])
def test_invalid_dataset_schema(recording, column, value):
    recording[column] = value
    with pytest.raises(ValueError):
        validate(recording)


def test_missing_bad_quality_and_implausible_rows_break_windows(recording):
    recording.loc[4, "heartRate"] = None
    recording.loc[5, "quality"] = "invalid"
    recording.loc[6, "spo2"] = 150
    assert validate(recording) == {"missing_rows": 1, "non_good_quality_rows": 1,
                                   "out_of_range_rows": 1, "duplicate_rows": 0}
    assert extract_features(recording).empty


def test_offline_sort_and_identical_duplicate_handling(recording):
    scrambled = pd.concat([recording.iloc[::-1], recording.iloc[[3]]], ignore_index=True)
    assert validate(scrambled)["duplicate_rows"] == 1
    pd.testing.assert_frame_equal(extract_features(recording), extract_features(scrambled))
    scrambled.loc[len(scrambled) - 1, "spo2"] = 99
    with pytest.raises(ValueError, match="Conflicting"):
        validate(scrambled)


@pytest.mark.parametrize("times", [[], [1, 2], [1, 2, 3, 3, 4], [1, 3, 2, 4, 5], [1, 2, 3, 5, 6]])
def test_invalid_live_windows(times):
    with pytest.raises(ValueError):
        window_features(times, [73] * len(times), [98] * len(times))


def test_feature_contract_constant_signals():
    features = window_features(range(5), [73] * 5, [98] * 5)
    assert list(features) == FEATURE_COLUMNS
    assert features["hr_std"] == features["spo2_std"] == 0
    assert features["hr_delta"] == features["spo2_delta"] == 0
