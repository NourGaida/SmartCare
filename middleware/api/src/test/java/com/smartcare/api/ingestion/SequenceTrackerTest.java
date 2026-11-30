package com.smartcare.api.ingestion;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SequenceTrackerTest {

    @Test
    void orderedSamplesAndGapsAreNotLate() {
        SequenceTracker tracker = new SequenceTracker();
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-1", 1));
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-1", 2));
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-1", 5), "a gap is not an ordering problem");
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-1", 5), "same sequence is a duplicate, handled by MongoDB");
    }

    @Test
    void lowerSequenceWithinTheSameBootIsLate() {
        SequenceTracker tracker = new SequenceTracker();
        tracker.recordAndCheckLate("sc-001", "boot-1", 10);
        assertTrue(tracker.recordAndCheckLate("sc-001", "boot-1", 7));
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-1", 11), "high-water mark is not lowered by a late sample");
    }

    @Test
    void newBootAndOtherDevicesStartFresh() {
        SequenceTracker tracker = new SequenceTracker();
        tracker.recordAndCheckLate("sc-001", "boot-1", 500);
        assertFalse(tracker.recordAndCheckLate("sc-001", "boot-2", 1), "reboot restarts the sequence");
        assertFalse(tracker.recordAndCheckLate("sc-002", "boot-1", 1));
        assertFalse(tracker.recordAndCheckLate(null, "boot-1", 1));
    }

    @Test
    void rejectionEventsNeverEchoThePayloadAndSanitiseTheTopic() {
        IngestionResult result = IngestionResult.rejected("out_of_range", "sc-001", 12L);
        String json = new String(RejectionEvent.payload(result, Instant.parse("2026-11-30T12:00:00Z")),
                StandardCharsets.UTF_8);
        assertEquals("{\"schemaVersion\":1,\"reason\":\"out_of_range\",\"receivedAtUtc\":\"2026-11-30T12:00:00Z\","
                + "\"deviceId\":\"sc-001\",\"sequence\":12}", json);
        assertEquals("smartcare/v1/rejected/sc-001", RejectionEvent.topic("smartcare/v1/rejected", "sc-001"));
        for (String hostile : new String[] {null, "", "a/b", "#", "+", "x".repeat(65), "dev ice"}) {
            assertEquals("smartcare/v1/rejected/_invalid", RejectionEvent.topic("smartcare/v1/rejected", hostile));
        }
        String unknown = new String(RejectionEvent.payload(IngestionResult.rejected("invalid_json"), Instant.EPOCH),
                StandardCharsets.UTF_8);
        assertTrue(unknown.contains("\"deviceId\":null"));
        assertTrue(unknown.contains("\"sequence\":null"));
    }

    @Test
    void rejectedTopicPrefixCanBeDisabledOrDefaulted() {
        assertEquals("smartcare/v1/rejected", IngestionConfig.parseRejectedTopicPrefix(null));
        assertEquals("smartcare/v1/rejected", IngestionConfig.parseRejectedTopicPrefix("smartcare/v1/#"));
        assertEquals("custom/rejects", IngestionConfig.parseRejectedTopicPrefix(" custom/rejects/ "));
        assertNull(IngestionConfig.parseRejectedTopicPrefix("none"));
        assertEquals("smartcare/v1/raw/#", IngestionConfig.DEFAULT_TOPIC);
    }
}
