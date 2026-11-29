package com.chatflow.websocket;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.entity.UserSession;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.UserRepository;
import com.chatflow.repository.UserSessionRepository;
import com.chatflow.service.MessageService;
import com.chatflow.service.MetricsService;
import com.chatflow.util.TextUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Entry point of the WebSocket engine at {@code /ws/chat}.
 *
 * <p>Lifecycle: the handshake has already been authenticated by {@link AuthHandshakeInterceptor}.
 * On open the connection is wrapped (thread-safe, bounded send buffer), registered, announced, audited and
 * sent a CONNECTED frame followed by any undelivered messages. Each frame is size-limited (container),
 * rate-limited (token bucket), parsed strictly, validated and dispatched. On close or transport error the
 * connection is cleaned up exactly once. A scheduled sweep closes connections that stopped heartbeating.</p>
 */
@Component
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);
    private static final String ATTR_CONNECTION = "chatflow.connection";

    private final WebSocketSessionManager sessions;
    private final PresenceManager presence;
    private final WebSocketEventHandler events;
    private final WsPayloads payloads;
    private final MessageService messageService;
    private final UserRepository users;
    private final UserSessionRepository userSessions;
    private final ThreadPoolTaskExecutor executor;
    private final MetricsService metrics;
    private final ChatFlowProperties.Websocket wsProps;
    private final ChatFlowProperties.Ratelimit rateProps;
    private final ObjectReader reader;
    private final TransactionTemplate tx;

    public ChatWebSocketHandler(WebSocketSessionManager sessions, PresenceManager presence,
                                WebSocketEventHandler events, WsPayloads payloads, MessageService messageService,
                                UserRepository users, UserSessionRepository userSessions,
                                @Qualifier("wsBroadcastExecutor") ThreadPoolTaskExecutor executor,
                                MetricsService metrics, ChatFlowProperties props, ObjectMapper mapper,
                                PlatformTransactionManager txm) {
        this.sessions = sessions;
        this.presence = presence;
        this.events = events;
        this.payloads = payloads;
        this.messageService = messageService;
        this.users = users;
        this.userSessions = userSessions;
        this.executor = executor;
        this.metrics = metrics;
        this.wsProps = props.websocket();
        this.rateProps = props.ratelimit();
        this.reader = mapper.readerFor(InboundMessage.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
        this.tx = new TransactionTemplate(txm);
    }

    // ------------------------------------------------------------------ open

    @Override
    public void afterConnectionEstablished(WebSocketSession raw) {
        applyLimits(raw);
        Map<String, Object> attrs = raw.getAttributes();
        Long userId = (Long) attrs.get(AuthHandshakeInterceptor.ATTR_USER_ID);
        if (userId == null) { // defence in depth; the interceptor already refused the handshake
            closeQuietly(raw, CloseStatus.POLICY_VIOLATION);
            return;
        }
        String displayName = users.findById(userId).map(u -> u.getDisplayName()).orElse(null);
        if (displayName == null) {
            closeQuietly(raw, CloseStatus.POLICY_VIOLATION);
            return;
        }
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(raw, wsProps.sendTimeLimitMs(),
                wsProps.sendBufferLimitBytes(), ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE);
        ClientConnection c = new ClientConnection(raw.getId(), userId,
                (String) attrs.get(AuthHandshakeInterceptor.ATTR_USERNAME), displayName,
                (String) attrs.get(AuthHandshakeInterceptor.ATTR_HTTP_SESSION), safe,
                rateProps.wsMessagesPerSecond(), rateProps.wsBurst());

        WebSocketSessionManager.RegisterResult result = sessions.register(c);
        switch (result) {
            case DUPLICATE -> {
                metrics.connectionsRejected.increment();
                closeQuietly(raw, CloseStatus.POLICY_VIOLATION);
                return;
            }
            case LIMIT_EXCEEDED -> {
                metrics.connectionsRejected.increment();
                c.send(payloads.error("TOO_MANY_CONNECTIONS", "Too many open connections for this account", null));
                closeQuietly(raw, WebSocketSessionManager.TOO_MANY_SESSIONS);
                return;
            }
            default -> { }
        }
        attrs.put(ATTR_CONNECTION, c);
        metrics.connectionsOpened.increment();
        presence.connected(c, result == WebSocketSessionManager.RegisterResult.FIRST_FOR_USER);

        c.send(payloads.of(EventType.CONNECTED, WsPayloads.fields(
                "sessionId", c.id(), "userId", userId, "username", c.username(),
                "serverTime", Instant.now(), "heartbeatIntervalMs", 25_000,
                "idleTimeoutMs", wsProps.idleTimeoutSeconds() * 1000L,
                "onlineUserIds", List.copyOf(sessions.onlineUserIds()))));

        executor.execute(() -> {
            auditOpen(c, attrs);
            replayUndelivered(c);
        });
    }

    /**
     * Payload limits: text frames above the limit make the container close the socket with 1009 (too big).
     * The container idle timeout is a backstop behind the heartbeat sweep.
     */
    private void applyLimits(WebSocketSession raw) {
        raw.setTextMessageSizeLimit(wsProps.maxTextMessageBytes());
        raw.setBinaryMessageSizeLimit(1024);
        if (raw instanceof NativeWebSocketSession nws) {
            jakarta.websocket.Session s = nws.getNativeSession(jakarta.websocket.Session.class);
            if (s != null) s.setMaxIdleTimeout((wsProps.idleTimeoutSeconds() + 30) * 1000L);
        }
    }

    /** Offline recipients: messages that arrived while no client was connected are pushed on reconnect. */
    private void replayUndelivered(ClientConnection c) {
        try {
            List<MessageDto> pending = messageService.undelivered(c.userId(), wsProps.offlineReplayLimit());
            for (MessageDto m : pending) {
                if (!c.isOpen()) return;
                c.send(payloads.of(EventType.CHAT_MESSAGE, m, Map.of("replay", true)));
            }
        } catch (RuntimeException e) {
            log.warn("Offline replay for user {} failed: {}", c.userId(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ frames

    @Override
    protected void handleTextMessage(WebSocketSession raw, TextMessage message) {
        ClientConnection c = (ClientConnection) raw.getAttributes().get(ATTR_CONNECTION);
        if (c == null) return;
        c.touch();
        metrics.framesIn.increment();

        InboundMessage in;
        try {
            in = reader.readValue(message.getPayload());
        } catch (JsonProcessingException e) {
            protocolError(c, "INVALID_JSON", "Frame is not a valid message object", null);
            return;
        } catch (java.io.IOException e) {
            protocolError(c, "INVALID_JSON", "Frame could not be read", null);
            return;
        }
        if (in == null) {
            protocolError(c, "INVALID_JSON", "Empty frame", null);
            return;
        }
        EventType type = EventType.parseClientType(in.type());
        if (type == null) {
            protocolError(c, "UNKNOWN_TYPE", "Unknown or missing message type", in.clientMessageId());
            return;
        }
        boolean allowed = EventType.RATE_LIMITED.contains(type) ? c.tryConsumeMessage() : c.tryConsumeControl();
        if (!allowed) {
            metrics.rateLimited.increment();
            c.send(payloads.error("RATE_LIMITED", "You are sending too fast. Slow down.", in.clientMessageId()));
            return;
        }
        try {
            events.handle(c, type, in);
        } catch (ApiException e) {
            c.send(payloads.error(e.getCode(), e.getMessage(), in.clientMessageId()));
        } catch (DataAccessException e) {
            log.warn("Database error while handling {} from user {}: {}", type, c.userId(), e.getMessage());
            c.send(payloads.error("SERVER_BUSY", "Temporary server problem, please retry", in.clientMessageId()));
        } catch (RuntimeException e) {
            log.error("Unexpected error while handling {} from user {}", type, c.userId(), e);
            c.send(payloads.error("INTERNAL_ERROR", "Unexpected server error", in.clientMessageId()));
        }
    }

    private void protocolError(ClientConnection c, String code, String msg, String clientMessageId) {
        metrics.protocolErrors.increment();
        c.send(payloads.error(code, msg, clientMessageId));
    }

    // ------------------------------------------------------------------ close / errors

    @Override
    public void handleTransportError(WebSocketSession raw, Throwable exception) {
        log.debug("Transport error on {}: {}", raw.getId(), exception.getMessage());
        closeQuietly(raw, CloseStatus.SERVER_ERROR);
        ClientConnection c = (ClientConnection) raw.getAttributes().get(ATTR_CONNECTION);
        if (c != null) cleanup(c, "TRANSPORT_ERROR");
    }

    @Override
    public void afterConnectionClosed(WebSocketSession raw, CloseStatus status) {
        ClientConnection c = (ClientConnection) raw.getAttributes().get(ATTR_CONNECTION);
        if (c != null) cleanup(c, "CLOSED_" + status.getCode());
    }

    /** Idempotent: whichever close path runs first does the work. */
    private void cleanup(ClientConnection c, String reason) {
        if (!c.markCleanedUp()) return;
        boolean last = sessions.unregister(c);
        metrics.connectionsClosed.increment();
        presence.disconnected(c, last);
        executor.execute(() -> auditClose(c, reason));
    }

    /** Heartbeat supervision: connections silent for longer than the idle timeout are considered stale. */
    @Scheduled(fixedDelayString = "${chatflow.websocket.stale-check-interval-ms:30000}")
    public void sweepStaleConnections() {
        long limit = wsProps.idleTimeoutSeconds() * 1000L;
        for (ClientConnection c : List.copyOf(sessions.all())) {
            if (c.idleMillis() > limit || !c.isOpen()) {
                metrics.staleSessionsClosed.increment();
                c.close(WebSocketSessionManager.HEARTBEAT_TIMEOUT);
                cleanup(c, "STALE");
            }
        }
    }

    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

    // ------------------------------------------------------------------ audit (user_sessions table)

    private void auditOpen(ClientConnection c, Map<String, Object> attrs) {
        try {
            tx.executeWithoutResult(s -> {
                UserSession us = new UserSession();
                us.setUser(users.getReferenceById(c.userId()));
                us.setWsSessionId(c.id());
                String http = c.httpSessionId();
                us.setHttpSessionHash(http == null ? null : TextUtils.sha256Hex(http));
                us.setIpAddress((String) attrs.get(AuthHandshakeInterceptor.ATTR_IP));
                us.setUserAgent(TextUtils.snippet((String) attrs.get(AuthHandshakeInterceptor.ATTR_USER_AGENT), 255));
                us.setConnectedAt(c.connectedAt());
                us.setLastHeartbeatAt(c.connectedAt());
                userSessions.save(us);
            });
        } catch (RuntimeException e) {
            log.debug("Session audit (open) failed: {}", e.getMessage());
        }
    }

    private void auditClose(ClientConnection c, String reason) {
        try {
            tx.executeWithoutResult(s -> userSessions.findByWsSessionId(c.id()).ifPresent(us -> {
                Instant now = Instant.now();
                us.setDisconnectedAt(now);
                us.setLastHeartbeatAt(now.minusMillis(c.idleMillis()));
                us.setCloseReason(TextUtils.snippet(reason, 120));
            }));
        } catch (RuntimeException e) {
            log.debug("Session audit (close) failed: {}", e.getMessage());
        }
    }

    private static void closeQuietly(WebSocketSession s, CloseStatus status) {
        try {
            if (s.isOpen()) s.close(status);
        } catch (Exception ignored) {
            // already closed
        }
    }
}
