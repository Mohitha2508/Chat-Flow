package com.chatflow.websocket;

import com.chatflow.dto.MessageDtos.MessageDto;
import com.chatflow.service.ChatEvents.MessageChanged;
import com.chatflow.service.ChatEvents.MessageCreated;
import com.chatflow.service.ChatEvents.ReceiptUpdated;
import com.chatflow.service.ChatEvents.RoomDeleted;
import com.chatflow.service.ChatEvents.RoomMembershipChanged;
import com.chatflow.service.ConversationService;
import com.chatflow.service.MetricsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.TextMessage;

import java.util.HashSet;
import java.util.Set;

/**
 * Decides who receives what, and hands delivery to the bounded fan-out pool.
 * All listeners run AFTER_COMMIT: a message is only routed once it is durable in MySQL, and no transaction
 * or DB connection is held while writing to sockets.
 *
 * <p>Isolation: direct messages go only to the two participants; room traffic only to the room's current
 * member snapshot (see {@link RoomSessionManager}). Recipients are always computed server-side.</p>
 */
@Component
public class MessageRouter {

    private static final Logger log = LoggerFactory.getLogger(MessageRouter.class);

    private final WebSocketSessionManager sessions;
    private final RoomSessionManager rooms;
    private final ConversationService conversations;
    private final WsPayloads payloads;
    private final ThreadPoolTaskExecutor executor;
    private final MetricsService metrics;

    public MessageRouter(WebSocketSessionManager sessions, RoomSessionManager rooms, ConversationService conversations,
                         WsPayloads payloads, @Qualifier("wsBroadcastExecutor") ThreadPoolTaskExecutor executor,
                         MetricsService metrics) {
        this.sessions = sessions;
        this.rooms = rooms;
        this.conversations = conversations;
        this.payloads = payloads;
        this.executor = executor;
        this.metrics = metrics;
    }

    @Order(10)
    @TransactionalEventListener(fallbackExecution = true)
    public void onMessageCreated(MessageCreated e) {
        long committedAt = System.nanoTime();
        executor.execute(() -> {
            deliver(e.message(), payloads.of(EventType.CHAT_MESSAGE, e.message()));
            metrics.fanoutLatency.recordNanos(System.nanoTime() - committedAt);
        });
    }

    @Order(10)
    @TransactionalEventListener(fallbackExecution = true)
    public void onMessageChanged(MessageChanged e) {
        EventType type = EventType.valueOf(e.type());
        executor.execute(() -> deliver(e.message(), payloads.of(type, e.message())));
    }

    @Order(10)
    @TransactionalEventListener(fallbackExecution = true)
    public void onReceipt(ReceiptUpdated e) {
        executor.execute(() -> {
            TextMessage frame = payloads.of(EventType.valueOf(e.type()), WsPayloads.fields(
                    "messageId", e.messageId(), "conversationId", e.conversationId(), "roomId", e.roomId(),
                    "userId", e.userId(), "receiptStatus", e.receiptStatus(), "status", e.aggregateStatus(),
                    "timestamp", e.at()));
            sessions.sendToUser(e.notifyUserId(), frame);
            // Also sync the reader's other tabs/devices (clears unread badges everywhere).
            if (e.userId() != null && e.userId() != e.notifyUserId()) sessions.sendToUser(e.userId(), frame);
        });
    }

    @Order(10)
    @TransactionalEventListener(fallbackExecution = true)
    public void onMembership(RoomMembershipChanged e) {
        EventType type = switch (e.action()) {
            case "JOINED", "ADDED" -> EventType.JOIN_ROOM;
            case "LEFT", "REMOVED" -> EventType.LEAVE_ROOM;
            default -> EventType.ROOM_MEMBER_UPDATED;
        };
        executor.execute(() -> {
            TextMessage frame = payloads.of(type, WsPayloads.fields(
                    "roomId", e.roomId(), "roomName", e.roomName(), "userId", e.userId(), "username", e.username(),
                    "displayName", e.displayName(), "action", e.action(), "role", e.role(), "actorId", e.actorId()));
            Set<Long> recipients = new HashSet<>(rooms.members(e.roomId()));
            recipients.add(e.userId()); // the affected user learns about it even after leaving / removal
            sessions.sendToUsers(recipients, frame);
        });
    }

    @Order(10)
    @TransactionalEventListener(fallbackExecution = true)
    public void onRoomDeleted(RoomDeleted e) {
        executor.execute(() -> sessions.sendToUsers(e.memberIds(), payloads.of(EventType.ROOM_DELETED,
                WsPayloads.fields("roomId", e.roomId(), "actorId", e.actorId()))));
    }

    /** Typing indicators: relayed to the other participants, never persisted, never echoed to the typer. */
    public void relayTyping(ClientConnection from, EventType type, Long conversationId, Long roomId) {
        TextMessage frame = payloads.of(type, WsPayloads.fields(
                "conversationId", conversationId, "roomId", roomId,
                "userId", from.userId(), "username", from.username(), "displayName", from.displayName()));
        Set<Long> recipients = conversationId != null
                ? conversations.participantIds(conversationId) : rooms.members(roomId);
        executor.execute(() -> {
            for (Long uid : recipients) if (uid != from.userId()) sessions.sendToUser(uid, frame);
        });
    }

    private void deliver(MessageDto m, TextMessage frame) {
        try {
            Set<Long> recipients = m.conversationId() != null
                    ? conversations.participantIds(m.conversationId())
                    : rooms.members(m.roomId());
            // Includes the sender's other connections, so every tab/device stays in sync.
            sessions.sendToUsers(recipients, frame);
        } catch (RuntimeException ex) {
            log.warn("Fan-out of message {} failed: {}", m.messageId(), ex.getMessage());
        }
    }
}
