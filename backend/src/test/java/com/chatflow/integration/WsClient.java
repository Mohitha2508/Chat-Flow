package com.chatflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/** Minimal JSON WebSocket test client built on java.net.http (no extra dependencies). */
public final class WsClient implements WebSocket.Listener {

    private static final ObjectMapper OM = new ObjectMapper();

    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final StringBuilder partial = new StringBuilder();
    public final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private WebSocket socket;

    public static WsClient connect(int port, String cookieHeader, String origin) {
        WsClient client = new WsClient();
        WebSocket.Builder b = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5));
        if (cookieHeader != null && !cookieHeader.isBlank()) b.header("Cookie", cookieHeader);
        if (origin != null) b.header("Origin", origin);
        client.socket = b.buildAsync(URI.create("ws://localhost:" + port + "/ws/chat"), client).join();
        client.awaitType("CONNECTED", 5000);
        return client;
    }

    public void send(Map<String, ?> frame) {
        try {
            socket.sendText(OM.writeValueAsString(frame), true).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void sendRaw(String text) {
        try {
            socket.sendText(text, true).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JsonNode awaitType(String type, long timeoutMs) {
        return await(n -> type.equals(n.path("type").asText()), timeoutMs);
    }

    /** Waits for (and consumes) the first frame matching the predicate. */
    public JsonNode await(Predicate<JsonNode> p, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (JsonNode n : received) {
                if (p.test(n)) {
                    received.remove(n);
                    return n;
                }
            }
            sleep(10);
        }
        throw new AssertionError("Timed out waiting for frame; received: " + received);
    }

    /** Asserts that no matching frame arrives within the window. */
    public void assertNone(Predicate<JsonNode> p, long windowMs) {
        long deadline = System.currentTimeMillis() + windowMs;
        while (System.currentTimeMillis() < deadline) {
            for (JsonNode n : received) if (p.test(n)) throw new AssertionError("Unexpected frame: " + n);
            sleep(20);
        }
    }

    public List<JsonNode> all(String type) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode n : received) if (type.equals(n.path("type").asText())) out.add(n);
        return out;
    }

    public long count(String type) {
        return received.stream().filter(n -> type.equals(n.path("type").asText())).count();
    }

    public void close() {
        try {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            socket.abort();
        }
    }

    public int awaitClose(long timeoutMs) {
        try {
            return closed.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            throw new AssertionError("Socket was not closed in time", e);
        }
    }

    // ---------------------------------------------------------------- listener

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            try {
                received.add(OM.readTree(partial.toString()));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            partial.setLength(0);
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        closed.complete(statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        closed.complete(-1);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
