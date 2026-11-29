package com.chatflow.websocket;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.service.ChatEvents.UserDisabled;
import com.chatflow.service.MetricsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.security.web.session.HttpSessionDestroyedEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registry of live connections. Two ConcurrentHashMaps:
 * <ul>
 *   <li>{@code connections}: wsSessionId -> connection (duplicate registration of an id is refused)</li>
 *   <li>{@code byUser}: userId -> concurrent set of that user's connections (multi-tab / multi-device)</li>
 * </ul>
 * Registration and removal use {@code compute}, which is atomic per key, so "first connection of this user"
 * and "last connection closed" are decided exactly once even under concurrent connects/disconnects. That is
 * what makes presence correct with several browser sessions.
 */
@Component
public class WebSocketSessionManager implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WebSocketSessionManager.class);

    public static final CloseStatus SESSION_EXPIRED = new CloseStatus(4401, "Session expired");
    public static final CloseStatus TOO_MANY_SESSIONS = new CloseStatus(4429, "Too many open connections");
    public static final CloseStatus HEARTBEAT_TIMEOUT = new CloseStatus(4408, "Heartbeat timeout");
    public static final CloseStatus ACCOUNT_DISABLED = new CloseStatus(4403, "Account disabled");

    public enum RegisterResult { FIRST_FOR_USER, ADDITIONAL, DUPLICATE, LIMIT_EXCEEDED }

    private final ConcurrentHashMap<String, ClientConnection> connections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Set<ClientConnection>> byUser = new ConcurrentHashMap<>();
    private final int maxPerUser;
    private final MetricsService metrics;
    private volatile boolean running;

    public WebSocketSessionManager(ChatFlowProperties props, MetricsService metrics) {
        this.maxPerUser = props.websocket().maxSessionsPerUser();
        this.metrics = metrics;
    }

    public RegisterResult register(ClientConnection c) {
        if (connections.putIfAbsent(c.id(), c) != null) return RegisterResult.DUPLICATE;
        RegisterResult[] result = new RegisterResult[1];
        byUser.compute(c.userId(), (uid, set) -> {
            if (set == null) set = ConcurrentHashMap.newKeySet();
            if (set.size() >= maxPerUser) {
                result[0] = RegisterResult.LIMIT_EXCEEDED;
                return set.isEmpty() ? null : set;
            }
            result[0] = set.isEmpty() ? RegisterResult.FIRST_FOR_USER : RegisterResult.ADDITIONAL;
            set.add(c);
            return set;
        });
        if (result[0] == RegisterResult.LIMIT_EXCEEDED) connections.remove(c.id(), c);
        return result[0];
    }

    /** @return true if this was the user's last open connection */
    public boolean unregister(ClientConnection c) {
        connections.remove(c.id(), c);
        AtomicBoolean last = new AtomicBoolean(false);
        byUser.computeIfPresent(c.userId(), (uid, set) -> {
            if (!set.remove(c)) return set;
            if (set.isEmpty()) {
                last.set(true);
                return null;
            }
            return set;
        });
        return last.get();
    }

    public boolean hasSessions(long userId) {
        Set<ClientConnection> set = byUser.get(userId);
        return set != null && !set.isEmpty();
    }

    public int sessionCount(long userId) {
        Set<ClientConnection> set = byUser.get(userId);
        return set == null ? 0 : set.size();
    }

    public Set<Long> onlineUserIds() {
        return Collections.unmodifiableSet(byUser.keySet());
    }

    public Collection<ClientConnection> all() {
        return connections.values();
    }

    public int connectionCount() {
        return connections.size();
    }

    public int onlineUserCount() {
        return byUser.size();
    }

    /** Sends to every connection of the user; returns the number of sockets written. */
    public int sendToUser(long userId, TextMessage msg) {
        Set<ClientConnection> set = byUser.get(userId);
        if (set == null) return 0;
        int n = 0;
        for (ClientConnection c : set) {
            if (c.send(msg)) n++;
            else metrics.sendFailures.increment();
        }
        metrics.framesOut.add(n);
        return n;
    }

    public int sendToUsers(Collection<Long> userIds, TextMessage msg) {
        int n = 0;
        for (Long uid : userIds) n += sendToUser(uid, msg);
        return n;
    }

    public int broadcastExcept(long excludedUserId, TextMessage msg) {
        int n = 0;
        for (Long uid : byUser.keySet()) if (uid != excludedUserId) n += sendToUser(uid, msg);
        return n;
    }

    public void closeUser(long userId, CloseStatus status) {
        Set<ClientConnection> set = byUser.get(userId);
        if (set != null) List.copyOf(set).forEach(c -> c.close(status));
    }

    /** Logout or HTTP session timeout: close every socket opened with that HTTP session. */
    @EventListener
    public void onHttpSessionDestroyed(HttpSessionDestroyedEvent event) {
        String id = event.getId();
        for (ClientConnection c : connections.values()) {
            if (id.equals(c.httpSessionId())) c.close(SESSION_EXPIRED);
        }
    }

    @EventListener
    public void onUserDisabled(UserDisabled event) {
        closeUser(event.userId(), ACCOUNT_DISABLED);
    }

    // ---- graceful shutdown: close sockets with 1001 GOING_AWAY before the web server stops

    @Override
    public void start() { running = true; }

    @Override
    public void stop() {
        running = false;
        int n = connections.size();
        connections.values().forEach(c -> c.close(CloseStatus.GOING_AWAY));
        if (n > 0) log.info("Closed {} WebSocket connection(s) for shutdown", n);
    }

    @Override
    public boolean isRunning() { return running; }

    /** Stop before the embedded web server (which uses a lower phase) so clients get a clean close frame. */
    @Override
    public int getPhase() { return Integer.MAX_VALUE - 100; }
}
