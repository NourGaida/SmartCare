package com.smartcare.api.ingestion;

import java.util.Objects;

/**
 * Outcome of one MQTT measurement. {@code bootId} is set for SAVED and DUPLICATE results
 * so the receiver can track per-boot sequence order.
 */
public record IngestionResult(Status status, String reason, String deviceId, Long sequence, String bootId) {

    public enum Status {
        SAVED,
        DUPLICATE,
        REJECTED
    }

    public IngestionResult {
        Objects.requireNonNull(status, "status");
        if (status == Status.REJECTED) {
            Objects.requireNonNull(reason, "reason");
        }
    }

    public static IngestionResult saved(String deviceId, long sequence) {
        return saved(deviceId, null, sequence);
    }

    public static IngestionResult saved(String deviceId, String bootId, long sequence) {
        return new IngestionResult(Status.SAVED, null, deviceId, sequence, bootId);
    }

    public static IngestionResult duplicate(String deviceId, long sequence) {
        return duplicate(deviceId, null, sequence);
    }

    public static IngestionResult duplicate(String deviceId, String bootId, long sequence) {
        return new IngestionResult(Status.DUPLICATE, null, deviceId, sequence, bootId);
    }

    public static IngestionResult rejected(String reason) {
        return new IngestionResult(Status.REJECTED, reason, null, null, null);
    }

    public static IngestionResult rejected(String reason, String deviceId, Long sequence) {
        return new IngestionResult(Status.REJECTED, reason, deviceId, sequence, null);
    }
}
