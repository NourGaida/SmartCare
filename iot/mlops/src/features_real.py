
from pathlib import Path
import pandas as pd
from iot.mlops.features import FEATURE_COLUMNS, WINDOW_SIZE, plausibility_mask, window_features

ROOT = Path(__file__).resolve().parents[1]
SPLIT_DIR = ROOT / "data/processed/bidmc/splits"
FEATURE_DIR = ROOT / "data/processed/bidmc/features"

def extract_features(df):
    rows = []
    optional = [name for name in ("label", "ruleFlag") if name in df]

    for recording_id, group in df.groupby("recordingId"):
        group = group.sort_values("timestampSeconds", kind="stable")
        valid = plausibility_mask(group["heartRate"], group["spo2"])
        if "quality" in group:
            valid &= group["quality"].eq("good").fillna(False)
        group = group.loc[valid & ~group["timestampSeconds"].duplicated(keep="first")]

        # Do not create windows across missing timestamps.
        segment_id = (
            group["timestampSeconds"].diff().ne(1)
        ).cumsum()

        for _, segment in group.groupby(segment_id):
            hr = segment["heartRate"].to_numpy()
            spo2 = segment["spo2"].to_numpy()
            times = segment["timestampSeconds"].to_numpy()

            for i in range(WINDOW_SIZE - 1, len(segment)):
                window = slice(i - WINDOW_SIZE + 1, i + 1)
                rows.append({
                    "recordingId": recording_id,
                    "timestampSeconds": times[i],
                    **window_features(times[window], hr[window], spo2[window]),
                    **{name: segment[name].iloc[i] for name in optional},
                })

    return pd.DataFrame(rows, columns=["recordingId", "timestampSeconds", *FEATURE_COLUMNS, *optional])


def main():
    FEATURE_DIR.mkdir(parents=True, exist_ok=True)

    for split in ["train", "val", "test"]:
        df = pd.read_csv(SPLIT_DIR / f"{split}.csv")

        features = extract_features(df)

        output = FEATURE_DIR / f"{split}_features.csv"
        features.to_csv(output, index=False)

        print(
            f"{split}: {len(features)} windows "
            f"saved to {output}"
        )


if __name__ == "__main__":
    main()
