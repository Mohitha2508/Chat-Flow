package com.chatflow.websocket;

import java.util.List;

/**
 * Strictly-typed incoming frame. Unknown properties are rejected by the reader, and the sender identity is
 * never part of it: the server takes it from the authenticated session.
 */
public record InboundMessage(
        String type,
        Long conversationId,
        Long roomId,
        Long recipientId,
        String content,
        String clientMessageId,
        Long replyToId,
        Long attachmentId,
        Long messageId,
        List<Long> messageIds,
        Long clientTime) { }
