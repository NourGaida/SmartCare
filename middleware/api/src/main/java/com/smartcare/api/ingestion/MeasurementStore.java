package com.smartcare.api.ingestion;

import com.smartcare.api.persistence.Measurement;
import com.smartcare.api.persistence.SaveResult;

import java.util.Optional;
import java.util.List;

public interface MeasurementStore {

    SaveResult save(Measurement measurement);

    default SaveResult saveForNotification(Measurement measurement) {
        return save(measurement);
    }

    default List<Measurement> pendingNotifications(int limit) {
        return List.of();
    }

    default void notificationDelivered(Measurement measurement) {
    }

    /**
     * The authoritative patientId stored for a persisted measurement, used to derive the
     * trusted assignment identity for the persisted-measurement notification. Defaults to
     * empty so stores that do not track ownership simply omit the assignment identity.
     */
    default Optional<String> storedPatientId(String deviceId, String bootId, long sequence) {
        return Optional.empty();
    }
}
