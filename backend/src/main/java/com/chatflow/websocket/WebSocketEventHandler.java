package com.chatflow.websocket;

import com.chatflow.dto.MessageDtos.SendResult;
import com.chatflow.exception.ApiException;
import com.chatflow.service.ConversationService;
import com.chatflow.service.MessageService;
import com.chatflow.service.ReceiptService;
import com.chatflow.service.RoomService;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Executes one validated inbound frame for an authenticated connection. Every action re-checks
 * authorization against the server-side identity ({@link ClientConnection#userId()}).
 * Business errors are thrown as {@link ApiException} and turned into ERROR frames by the caller.
 */
@Component
public class WebSocketEventHandler {

    private final MessageService messages;
    private final ConversationService conversations;
    private final RoomService rooms;
    private final ReceiptService receipts;
    private final MessageRouter router;
    private final WsPayloads payloads;

    public WebSocketEventHandler(MessageService messages, ConversationService conversations, RoomService rooms,
                                 ReceiptService receipts, MessageRouter router, WsPayloads payloads) {
        this.messages = messages;
        this.conversations = conversations;
        this.rooms = rooms;
        this.receipts = receipts;
        this.router = router;
        this.payloads = payloads;
    }

    public void handle(ClientConnection c, EventType type, InboundMessage in) {
        switch (type) {
            case HEARTBEAT -> c.send(payloads.of(EventType.HEARTBEAT, WsPayloads.fields(
                    "serverTime", Instant.now(), "clientTime", in.clientTime())));
            case CHAT_MESSAGE -> chat(c, in);
            case PRIVATE_MESSAGE -> privateMessage(c, in);
            case JOIN_ROOM -> {
                long roomId = require(in.roomId(), "roomId");
                rooms.join(roomId, c.userId());
                c.send(payloads.of(EventType.JOIN_ROOM, WsPayloads.fields(
                        "roomId", roomId, "userId", c.userId(), "action", "JOINED", "self", true)));
            }
            case LEAVE_ROOM -> {
                long roomId = require(in.roomId(), "roomId");
                rooms.leave(roomId, c.userId());
            }
            case TYPING_START, TYPING_STOP -> typing(c, type, in);
            case MESSAGE_DELIVERED -> {
                List<Long> ids = in.messageIds() != null ? in.messageIds()
                        : in.messageId() != null ? List.of(in.messageId()) : List.of();
                if (ids.isEmpty()) throw ApiException.badRequest("messageId or messageIds is required");
                if (ids.size() > 100) throw ApiException.badRequest("At most 100 messageIds per acknowledgement");
                receipts.markDelivered(c.userId(), ids);
            }
            case MESSAGE_READ -> receipts.markReadUpTo(c.userId(), require(in.messageId(), "messageId"));
            default -> throw ApiException.badRequest("Unsupported event type");
        }
    }

    private void chat(ClientConnection c, InboundMessage in) {
        boolean toConversation = in.conversationId() != null;
        boolean toRoom = in.roomId() != null;
        if (toConversation == toRoom) throw ApiException.badRequest("Provide exactly one of conversationId or roomId");
        SendResult result = toConversation
                ? messages.sendToConversation(c.userId(), in.conversationId(), in.content(), in.clientMessageId(),
                        in.replyToId(), in.attachmentId())
                : messages.sendToRoom(c.userId(), in.roomId(), in.content(), in.clientMessageId(),
                        in.replyToId(), in.attachmentId());
        ack(c, result);
    }

    private void privateMessage(ClientConnection c, InboundMessage in) {
        long recipient = require(in.recipientId(), "recipientId");
        long conversationId = conversations.getOrCreateDirect(c.userId(), recipient);
        ack(c, messages.sendToConversation(c.userId(), conversationId, in.content(), in.clientMessageId(),
                in.replyToId(), in.attachmentId()));
    }

    /** Server acknowledgement to the sending connection: persisted with an id, status SENT. */
    private void ack(ClientConnection c, SendResult r) {
        c.send(payloads.of(EventType.MESSAGE_ACK, WsPayloads.fields(
                "clientMessageId", r.message().clientMessageId(),
                "messageId", r.message().messageId(),
                "conversationId", r.message().conversationId(),
                "roomId", r.message().roomId(),
                "status", r.message().status(),
                "timestamp", r.message().timestamp(),
                "duplicate", r.duplicate(),
                "message", r.message())));
    }

    private void typing(ClientConnection c, EventType type, InboundMessage in) {
        boolean toConversation = in.conversationId() != null;
        if (toConversation == (in.roomId() != null)) {
            throw ApiException.badRequest("Provide exactly one of conversationId or roomId");
        }
        if (toConversation) conversations.requireParticipant(in.conversationId(), c.userId());
        else rooms.requireMember(in.roomId(), c.userId());
        String key = toConversation ? "c" + in.conversationId() : "r" + in.roomId();
        if (type == EventType.TYPING_START && !c.allowTyping(key)) return; // throttled, silently dropped
        router.relayTyping(c, type, in.conversationId(), in.roomId());
    }

    private static long require(Long value, String field) {
        if (value == null || value <= 0) throw ApiException.badRequest(field + " is required");
        return value;
    }
}
