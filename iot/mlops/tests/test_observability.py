from iot.mlops.observability import DriftMonitor, Metrics, population_stability


def test_psi_only_reports_after_enough_windows_and_distinguishes_score_shift():
    stats = Metrics()
    reference = {key: {"edges": [0.5], "counts": [50, 50]} for key in ("hr_mean", "score")}
    monitor = DriftMonitor(reference, stats, minimum_samples=20)
    for i in range(19):
        monitor.record({"hr_mean": i % 2, "score": 1})
    assert "ml_drift_warning_score" not in stats.gauges
    monitor.record({"hr_mean": 1, "score": 1})
    assert stats.gauges["ml_drift_warning_hr_mean"] == 0
    assert stats.gauges["ml_drift_warning_score"] == 1
    assert population_stability([10, 20], [10, 20]) == 0


def test_prometheus_histogram_reports_cumulative_buckets():
    stats = Metrics()
    stats.observe("score", 0.2, (0, 1))
    stats.observe("score", 2, (0, 1))
    assert 'smartcare_score_bucket{le="1"} 1' in stats.render()
    assert 'smartcare_score_bucket{le="+Inf"} 2' in stats.render()
