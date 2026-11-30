package com.smartcare.api.ingestion;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Highest persisted sequence per (deviceId, bootId), replacing the Node-RED flow's
 * in-memory high-water mark. SmartCare V1 policy:
 * <ul>
 *   <li>exact duplicates are rejected durably by the MongoDB unique index;</li>
 *   <li>a late measurement (sequence below the boot's high-water mark) is still stored,
 *       because it is real patient history, but it is not forwarded to the rule detector,
 *       whose duration logic expects ordered samples.</li>
 * </ul>
 * The map is bounded; after a restart it starts empty, exactly like the former gateway.
 */
@ApplicationScoped
public class SequenceTracker {

    static final int MAX_TRACKED_BOOTS = 10_000;
    private final ConcurrentHashMap<String, Long> highest = new ConcurrentHashMap<>();

    /** Records a persisted sample and returns true when it arrived after a higher sequence. */
    public boolean recordAndCheckLate(String deviceId, String bootId, long sequence) {
        if (deviceId == null || bootId == null) return false;
        if (highest.size() >= MAX_TRACKED_BOOTS) highest.clear();
        String key = deviceId + '\u0000' + bootId;
        boolean[] late = {false};
        highest.compute(key, (k, previous) -> {
            if (previous != null && sequence < previous) {
                late[0] = true;
                return previous;
            }
            return previous == null ? sequence : Math.max(previous, sequence);
        });
        return late[0];
    }
}
