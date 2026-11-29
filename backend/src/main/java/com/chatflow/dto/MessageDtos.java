package com.chatflow.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class MessageDtos {
    private MessageDtos() { }

    public static final int MAX_CONTENT_LENGTH = 4000;

    /**
     * Wire representation of a message (REST and WebSocket). Deleted messages are tombstones:
     * {@code deleted=true}, {@code content=null}, no attachment.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record MessageDto(Long messageId, Long conversationId, Long roomId,
                             Long senderId, String senderUsername, String senderDisplayName, String senderAvatarUrl,
                             String content, Instant timestamp, String status,
                             boolean edited, Instant editedAt, boolean deleted,
                             ReplyPreview replyTo, AttachmentDto attachment, String clientMessageId) { }

    public record ReplyPreview(Long messageId, Long senderId, String senderDisplayName, String snippet, boolean deleted) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AttachmentDto(Long id, String filename, String mimeType, long size, String kind,
                                String downloadUrl, String previewUrl, Instant uploadedAt) { }

    public record SendMessageRequest(
            @Size(max = MAX_CONTENT_LENGTH) String content,
            @NotBlank @Size(max = 64) @Pattern(regexp = "^[A-Za-z0-9_.:-]+$") String clientMessageId,
            Long replyToId,
            Long attachmentId) { }

    public record EditMessageRequest(@NotBlank @Size(max = MAX_CONTENT_LENGTH) String content) { }

    public record DeliveredRequest(@NotEmpty @Size(max = 100) List<Long> messageIds) { }

    public record ReportRequest(@NotBlank @Size(max = 500) String reason) { }

    public record ReceiptDto(Long userId, String username, String displayName, String status,
                             Instant deliveredAt, Instant readAt) { }

    /** Result of a send: {@code duplicate=true} when the idempotency key was already used. */
    public record SendResult(MessageDto message, boolean duplicate) { }
}
