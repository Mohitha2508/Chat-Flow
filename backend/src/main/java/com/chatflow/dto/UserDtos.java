package com.chatflow.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public final class UserDtos {
    private UserDtos() { }

    /** Public profile visible to any authenticated user. */
    public record UserDto(Long id, String username, String displayName, String bio, String avatarUrl,
                          boolean online, Instant lastSeenAt, Instant joinedAt) { }

    /** The signed-in user's own profile. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MeDto(Long id, String username, String email, String displayName, String bio, String avatarUrl,
                        String role, boolean online, Instant lastSeenAt, Instant joinedAt) { }

    public record UpdateProfileRequest(@NotBlank @Size(max = 64) String displayName,
                                       @Size(max = 280) String bio) { }
}
