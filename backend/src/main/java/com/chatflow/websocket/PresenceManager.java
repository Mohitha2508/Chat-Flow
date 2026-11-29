package com.chatflow.websocket;

import com.chatflow.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Set;

/**
 * Online/offline presence derived from live connections. A user is online while at least one connection is
 * open; USER_OFFLINE is emitted only when the LAST connection closes (multi-tab safe). Last-seen is
 * persisted on connect and on final disconnect.
 */
@Component
public class PresenceManager {

    private static final Logger log = LoggerFactory.getLogger(PresenceManager.class);

    private final WebSocketSessionManager sessions;
    private final UserRepository users;
    private final WsPayloads payloads;
    private final ThreadPoolTaskExecutor executor;
    private final TransactionTemplate tx;

    public PresenceManager(WebSocketSessionManager sessions, UserRepository users, WsPayloads payloads,
                           @Qualifier("wsBroadcastExecutor") ThreadPoolTaskExecutor executor,
                           PlatformTransactionManager txm) {
        this.sessions = sessions;
        this.users = users;
        this.payloads = payloads;
        this.executor = executor;
        this.tx = new TransactionTemplate(txm);
    }

    public boolean isOnline(long userId) {
        return sessions.hasSessions(userId);
    }

    public Set<Long> onlineUserIds() {
        return sessions.onlineUserIds();
    }

    public void connected(ClientConnection c, boolean firstForUser) {
        Instant now = Instant.now();
        executor.execute(() -> {
            touchLastSeen(c.userId(), now);
            if (firstForUser && isOnline(c.userId())) {
                sessions.broadcastExcept(c.userId(), payloads.of(EventType.USER_ONLINE, WsPayloads.fields(
                        "userId", c.userId(), "username", c.username(), "displayName", c.displayName(),
                        "timestamp", now)));
            }
        });
    }

    public void disconnected(ClientConnection c, boolean lastForUser) {
        if (!lastForUser) return;
        Instant now = Instant.now();
        executor.execute(() -> {
            touchLastSeen(c.userId(), now);
            // The user may have reconnected meanwhile; only announce offline if still offline.
            if (!isOnline(c.userId())) {
                sessions.broadcastExcept(c.userId(), payloads.of(EventType.USER_OFFLINE, WsPayloads.fields(
                        "userId", c.userId(), "username", c.username(), "lastSeenAt", now)));
            }
        });
    }

    private void touchLastSeen(long userId, Instant at) {
        try {
            tx.executeWithoutResult(s -> users.updateLastSeen(userId, at));
        } catch (RuntimeException e) {
            log.warn("Could not update last-seen for user {}: {}", userId, e.getMessage());
        }
    }
}
