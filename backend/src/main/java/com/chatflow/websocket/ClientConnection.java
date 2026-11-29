package com.chatflow.websocket;

import com.chatflow.util.TokenBucket;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One live WebSocket connection of an authenticated user. The wrapped session is a
 * {@code ConcurrentWebSocketSessionDecorator}, so {@link #send} is safe from any thread: concurrent senders
 * are buffered (bounded) instead of blocking, and a client that cannot keep up is disconnected.
 */
public final class ClientConnection {

    private final String id;
    private final long userId;
    private final String username;
    private final String displayName;
    private final String httpSessionId;
    private final WebSocketSession session;
    private final Instant connectedAt = Instant.now();
    private final AtomicLong lastActivity = new AtomicLong(System.currentTimeMillis());
    private final AtomicBoolean cleanedUp = new AtomicBoolean(false);
    private final TokenBucket messageBucket;
    private final TokenBucket controlBucket;
    private final ConcurrentHashMap<String, Long> typingThrottle = new ConcurrentHashMap<>();

    public ClientConnection(String id, long userId, String username, String displayName, String httpSessionId,
                            WebSocketSession session, double msgPerSecond, double burst) {
        this.id = id;
        this.userId = userId;
        this.username = username;
        this.displayName = displayName;
        this.httpSessionId = httpSessionId;
        this.session = session;
        this.messageBucket = new TokenBucket(burst, msgPerSecond);
        // Acks, typing and heartbeats are cheap but still bounded.
        this.controlBucket = new TokenBucket(burst * 4, msgPerSecond * 5);
    }

    public boolean send(TextMessage message) {
        if (!session.isOpen()) return false;
        try {
            session.sendMessage(message);
            return true;
        } catch (Exception e) {
            // IOException, or SessionLimitExceededException when the client is too slow (session is closed)
            return false;
        }
    }

    public void close(CloseStatus status) {
        try {
            if (session.isOpen()) session.close(status);
        } catch (Exception ignored) {
            // already closing
        }
    }

    public void touch() { lastActivity.set(System.currentTimeMillis()); }

    public long idleMillis() { return System.currentTimeMillis() - lastActivity.get(); }

    /** True exactly once: guarantees cleanup runs a single time even if close paths race. */
    public boolean markCleanedUp() { return cleanedUp.compareAndSet(false, true); }

    /** Allows one TYPING_START per target every 2 seconds. */
    public boolean allowTyping(String targetKey) {
        long now = System.currentTimeMillis();
        Long prev = typingThrottle.get(targetKey);
        if (prev != null && now - prev < 2000) return false;
        typingThrottle.put(targetKey, now);
        return true;
    }

    public boolean tryConsumeMessage() { return messageBucket.tryConsume(); }
    public boolean tryConsumeControl() { return controlBucket.tryConsume(); }

    public String id() { return id; }
    public long userId() { return userId; }
    public String username() { return username; }
    public String displayName() { return displayName; }
    public String httpSessionId() { return httpSessionId; }
    public WebSocketSession session() { return session; }
    public Instant connectedAt() { return connectedAt; }
    public boolean isOpen() { return session.isOpen(); }
}
