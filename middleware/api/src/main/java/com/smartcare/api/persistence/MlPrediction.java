package com.smartcare.api.persistence;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * An experimental, shadow-mode anomaly prediction. {@code clinicalAlert} is required to be
 * false here as well as in the Mongo validator: a stored ML score must never be able to
 * stand in for a clinical decision (§15).
 */
public record MlPrediction(
        String predictionId,
        String deviceId,
        String assignmentId,
        long windowStart,
        long windowEnd,
        int windowSize,
        double anomalyScore,
        Double threshold,
        boolean isAnomaly,
        String modelChecksum,
        String modelVersion,
        String mode,
        boolean clinicalAlert,
        Instant createdAt) {

    public MlPrediction(String predictionId, String deviceId, String assignmentId, long windowStart,
                        long windowEnd, int windowSize, double anomalyScore, Double threshold,
                        boolean isAnomaly, String modelChecksum, String mode, boolean clinicalAlert, Instant createdAt) {
        this(predictionId, deviceId, assignmentId, windowStart, windowEnd, windowSize, anomalyScore, threshold,
                isAnomaly, modelChecksum, null, mode, clinicalAlert, createdAt);
    }

    public MlPrediction {
        if (predictionId == null || predictionId.isBlank()) {
            throw new IllegalArgumentException("predictionId is required");
        }
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId is required");
        }
        if (mode == null || mode.isBlank()) {
            throw new IllegalArgumentException("mode is required");
        }
        if (clinicalAlert) {
            throw new IllegalArgumentException("clinicalAlert must be false for experimental predictions");
        }
        if (!Double.isFinite(anomalyScore) || threshold != null && !Double.isFinite(threshold)) {
            throw new IllegalArgumentException("Prediction values must be finite");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("createdAt is required");
        }
        createdAt = createdAt.truncatedTo(ChronoUnit.MILLIS);
    }
}
