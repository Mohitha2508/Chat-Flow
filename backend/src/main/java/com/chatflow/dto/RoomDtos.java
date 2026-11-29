package com.chatflow.dto;

import com.chatflow.entity.RoomRole;
import com.chatflow.entity.RoomVisibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public final class RoomDtos {
    private RoomDtos() { }

    public record CreateRoomRequest(
            @NotBlank @Size(min = 3, max = 64)
            @Pattern(regexp = "^[\\p{L}\\p{N} _.#&()-]+$", message = "contains unsupported characters")
            String name,
            @Size(max = 500) String description,
            RoomVisibility visibility) { }

    public record UpdateRoomRequest(@Size(max = 500) String description, RoomVisibility visibility) { }

    public record AddMemberRequest(@NotNull Long userId) { }

    public record UpdateMemberRoleRequest(@NotNull RoomRole role) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RoomDto(Long id, String name, String description, String visibility,
                          Long ownerId, String ownerDisplayName, long memberCount,
                          boolean joined, String myRole, long unreadCount,
                          MessageDtos.MessageDto lastMessage, Instant lastMessageAt, Instant createdAt) { }

    public record RoomMemberDto(Long userId, String username, String displayName, String avatarUrl,
                                String role, boolean online, Instant lastSeenAt, Instant joinedAt) { }
}
