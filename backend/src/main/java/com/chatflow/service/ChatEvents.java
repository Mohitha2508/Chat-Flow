package com.chatflow.service;

import com.chatflow.dto.MessageDtos.MessageDto;

import java.time.Instant;
import java.util.List;

/**
 * Domain events published inside a transaction and consumed AFTER_COMMIT by the WebSocket layer,
 * so nothing is broadcast unless it was persisted, and no transaction is held open during network I/O.
 */
public final class ChatEvents {
    private ChatEvents() { }

    public record MessageCreated(MessageDto message) { }

    /** type = MESSAGE_EDITED | MESSAGE_DELETED */
    public record MessageChanged(String type, MessageDto message) { }

    /**
     * type = MESSAGE_DELIVERED | MESSAGE_READ. Delivered to {@code notifyUserId} (normally the message sender)
     * and, when present and different, to {@code userId} (the acknowledging user, to sync their other tabs).
     * Room aggregates carry userId = null; a reader's room read-sync has notifyUserId = userId = reader.
     */
    public record ReceiptUpdated(String type, long messageId, Long conversationId, Long roomId, long notifyUserId,
                                 Long userId, String receiptStatus, String aggregateStatus, Instant at) { }

    /** action = JOINED | LEFT | ADDED | REMOVED | ROLE_CHANGED */
    public record RoomMembershipChanged(long roomId, String roomName, long userId, String username,
                                        String displayName, String action, String role, long actorId) { }

    public record RoomDeleted(long roomId, String roomName, List<Long> memberIds, long actorId) { }

    public record UserDisabled(long userId) { }
}
