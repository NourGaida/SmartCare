package com.smartcare.api.ownership;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssignmentIdTest {

    @Test
    void derivesAStableOpaqueIdForAnOwnedMeasurement() {
        String id = AssignmentId.of("device-1", "patient-A");
        assertTrue(id.startsWith("a1_"));
        assertEquals(25, id.length());
        // Deterministic: the same assignment always maps to the same id.
        assertEquals(id, AssignmentId.of("device-1", "patient-A"));
        // Opaque: the raw patientId never appears in the identifier.
        assertFalse(id.contains("patient-A"));
    }

    @Test
    void changesWhenTheDeviceIsReassignedToAnotherPatient() {
        assertNotEquals(
                AssignmentId.of("device-1", "patient-A"),
                AssignmentId.of("device-1", "patient-B"));
    }

    @Test
    void distinguishesTheSamePatientOnDifferentDevices() {
        assertNotEquals(
                AssignmentId.of("device-1", "patient-A"),
                AssignmentId.of("device-2", "patient-A"));
    }

    @Test
    void returnsNullWhenThereIsNoResolvedOwner() {
        assertNull(AssignmentId.of("device-1", null));
        assertNull(AssignmentId.of("device-1", " "));
        assertNull(AssignmentId.of(null, "patient-A"));
        assertNull(AssignmentId.of(" ", "patient-A"));
    }
}
