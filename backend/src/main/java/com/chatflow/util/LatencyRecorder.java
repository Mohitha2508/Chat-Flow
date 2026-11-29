package com.chatflow.util;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Lock-free latency recorder: a ring buffer of the most recent samples (microseconds) plus totals.
 * Percentiles are computed on demand from the ring, which is cheap at admin-dashboard frequency.
 */
public final class LatencyRecorder {

    private final AtomicLongArray ring;
    private final AtomicLong cursor = new AtomicLong();
    private final LongAdder count = new LongAdder();
    private final LongAdder totalMicros = new LongAdder();
    private final AtomicLong maxMicros = new AtomicLong();

    public LatencyRecorder(int capacity) {
        this.ring = new AtomicLongArray(capacity);
    }

    public void recordNanos(long nanos) {
        long micros = Math.max(0, nanos / 1000);
        ring.set((int) (cursor.getAndIncrement() % ring.length()), micros);
        count.increment();
        totalMicros.add(micros);
        maxMicros.accumulateAndGet(micros, Math::max);
    }

    public Map<String, Object> snapshot() {
        long n = count.sum();
        int filled = (int) Math.min(n, ring.length());
        long[] samples = new long[filled];
        for (int i = 0; i < filled; i++) samples[i] = ring.get(i);
        Arrays.sort(samples);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("samples", n);
        m.put("avgMs", n == 0 ? 0 : round(totalMicros.sum() / (double) n / 1000d));
        m.put("p50Ms", percentile(samples, 0.50));
        m.put("p95Ms", percentile(samples, 0.95));
        m.put("p99Ms", percentile(samples, 0.99));
        m.put("maxMs", round(maxMicros.get() / 1000d));
        return m;
    }

    private static double percentile(long[] sorted, double p) {
        if (sorted.length == 0) return 0;
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        return round(sorted[Math.max(0, Math.min(idx, sorted.length - 1))] / 1000d);
    }

    private static double round(double v) {
        return Math.round(v * 100d) / 100d;
    }
}
