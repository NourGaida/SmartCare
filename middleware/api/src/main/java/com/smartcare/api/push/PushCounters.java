package com.smartcare.api.push;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.concurrent.atomic.LongAdder;

@ApplicationScoped
public class PushCounters {
    private final LongAdder sent = new LongAdder(), expired = new LongAdder(), failed = new LongAdder(), dropped = new LongAdder();
    void sent() { sent.increment(); }
    void expired() { expired.increment(); }
    void failed() { failed.increment(); }
    void dropped() { dropped.increment(); }
    public Snapshot snapshot() { return new Snapshot(sent.sum(), expired.sum(), failed.sum(), dropped.sum()); }
    public record Snapshot(long sent, long expired, long failed, long dropped) {}
}
