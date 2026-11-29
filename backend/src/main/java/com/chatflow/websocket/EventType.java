package com.chatflow.websocket;

import java.util.EnumSet;
import java.util.Set;

/** Every frame on /ws/chat is a JSON object whose {@code type} is one of these. See docs/websocket-protocol.md. */
public enum EventType {
    // client -> server (and echoed server -> client where noted)
    CHAT_MESSAGE,        // send to a conversation or a room; server -> client: a new message
    PRIVATE_MESSAGE,     // send to a user by id (conversation created on demand)
    JOIN_ROOM,           // join a public room; server -> client: a member joined
    LEAVE_ROOM,          // leave a room; server -> client: a member left / was removed
    TYPING_START,
    TYPING_STOP,
    MESSAGE_DELIVERED,   // explicit delivery acknowledgement; server -> sender: receipt update
    MESSAGE_READ,        // explicit read acknowledgement (up to messageId); server -> sender: receipt update
    HEARTBEAT,           // keep-alive; server replies with HEARTBEAT
    // server -> client only
    CONNECTED,
    MESSAGE_ACK,         // the sender's message was persisted (status SENT) - carries clientMessageId
    MESSAGE_EDITED,
    MESSAGE_DELETED,
    ROOM_MEMBER_UPDATED,
    ROOM_DELETED,
    USER_ONLINE,
    USER_OFFLINE,
    ERROR;

    public static final Set<EventType> CLIENT_TYPES = EnumSet.of(CHAT_MESSAGE, PRIVATE_MESSAGE, JOIN_ROOM, LEAVE_ROOM,
            TYPING_START, TYPING_STOP, MESSAGE_DELIVERED, MESSAGE_READ, HEARTBEAT);

    /** Types that cost a token from the per-connection message bucket. */
    public static final Set<EventType> RATE_LIMITED = EnumSet.of(CHAT_MESSAGE, PRIVATE_MESSAGE, JOIN_ROOM, LEAVE_ROOM);

    public static EventType parseClientType(String raw) {
        if (raw == null) return null;
        try {
            EventType t = EventType.valueOf(raw);
            return CLIENT_TYPES.contains(t) ? t : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
