package com.chatflow.dto;

import jakarta.validation.constraints.NotNull;

import java.time.Instant;

public final class ConversationDtos {
    private ConversationDtos() { }

    public record CreateConversationRequest(@NotNull Long userId) { }

    public record ConversationDto(Long id, UserDtos.UserDto otherUser, MessageDtos.MessageDto lastMessage,
                                  long unreadCount, Instant lastMessageAt, Instant createdAt) { }
}
