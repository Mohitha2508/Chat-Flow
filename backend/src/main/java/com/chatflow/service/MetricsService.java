package com.chatflow.service;

import com.chatflow.util.LatencyRecorder;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** In-process counters and latency histograms surfaced on the admin statistics endpoint. */
@Component
public class MetricsService {

    public final LongAdder connectionsOpened = new LongAdder();
    public final LongAdder connectionsClosed = new LongAdder();
    public final LongAdder connectionsRejected = new LongAdder();
    public final LongAdder staleSessionsClosed = new LongAdder();
    public final LongAdder framesIn = new LongAdder();
    public final LongAdder framesOut = new LongAdder();
    public final LongAdder sendFailures = new LongAdder();
    public final LongAdder messagesPersisted = new LongAdder();
    public final LongAdder duplicateSubmissions = new LongAdder();
    public final LongAdder rateLimited = new LongAdder();
    public final LongAdder protocolErrors = new LongAdder();
    public final LongAdder deliveryAcks = new LongAdder();
    public final LongAdder readAcks = new LongAdder();
    public final LongAdder lockRetries = new LongAdder();
    public final LongAdder aggregateUpdates = new LongAdder();

    /** Time to validate + persist a message (one DB transaction). */
    public final LatencyRecorder persistLatency = new LatencyRecorder(4096);
    /** Time from commit to the frame being handed to every recipient socket. */
    public final LatencyRecorder fanoutLatency = new LatencyRecorder(4096);
    /** Message creation to the recipient's explicit DELIVERED acknowledgement (end-to-end, server clock). */
    public final LatencyRecorder deliveryAckLatency = new LatencyRecorder(4096);

    private final long startedAt = System.currentTimeMillis();

    public long uptimeSeconds() {
        return (System.currentTimeMillis() - startedAt) / 1000;
    }

    public Map<String, Object> counters() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("connectionsOpened", connectionsOpened.sum());
        m.put("connectionsClosed", connectionsClosed.sum());
        m.put("connectionsRejected", connectionsRejected.sum());
        m.put("staleSessionsClosed", staleSessionsClosed.sum());
        m.put("framesIn", framesIn.sum());
        m.put("framesOut", framesOut.sum());
        m.put("sendFailures", sendFailures.sum());
        m.put("messagesPersisted", messagesPersisted.sum());
        m.put("duplicateSubmissions", duplicateSubmissions.sum());
        m.put("rateLimited", rateLimited.sum());
        m.put("protocolErrors", protocolErrors.sum());
        m.put("deliveryAcks", deliveryAcks.sum());
        m.put("readAcks", readAcks.sum());
        m.put("lockRetries", lockRetries.sum());
        m.put("aggregateUpdates", aggregateUpdates.sum());
        return m;
    }

    public Map<String, Object> latencies() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("persist", persistLatency.snapshot());
        m.put("fanout", fanoutLatency.snapshot());
        m.put("deliveryAck", deliveryAckLatency.snapshot());
        return m;
    }
}
