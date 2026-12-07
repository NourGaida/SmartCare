"""Shared feature order and quality policy for five consecutive 1 Hz samples."""

import numpy as np

FEATURE_SCHEMA_VERSION = "1"
WINDOW_SIZE = 5
FEATURE_COLUMNS = [
    f"{signal}_{stat}"
    for signal in ("hr", "spo2")
    for stat in ("mean", "std", "min", "max", "delta")
]


def plausibility_mask(hr, spo2):
    return (30 <= hr) & (hr <= 220) & (50 <= spo2) & (spo2 <= 100)


def window_features(times, hr, spo2):
    times = np.asarray(times, dtype=float)
    hr = np.asarray(hr, dtype=float)
    spo2 = np.asarray(spo2, dtype=float)
    if any(values.shape != (WINDOW_SIZE,) for values in (times, hr, spo2)):
        raise ValueError(f"Exactly {WINDOW_SIZE} measurements are required")
    if not (
        np.isfinite(times).all()
        and (times >= 0).all()
        and (times == np.floor(times)).all()
        and (np.diff(times) == 1).all()
    ):
        raise ValueError("Measurements must be consecutive at 1-second intervals")
    if not plausibility_mask(hr, spo2).all():
        raise ValueError("Invalid or missing measurement")

    values = []
    for signal in (hr, spo2):
        values.extend(
            (
                signal.mean(),
                signal.std(),
                signal.min(),
                signal.max(),
                signal[-1] - signal[0],
            )
        )
    return dict(zip(FEATURE_COLUMNS, map(float, values), strict=True))
