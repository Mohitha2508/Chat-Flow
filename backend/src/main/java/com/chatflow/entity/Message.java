package com.chatflow.entity;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * A chat message. Exactly one of {@code conversation} (direct chat) or {@code room} (group chat) is set.
 *
 * <p>Soft-delete policy: deleting sets {@code deletedAt}/{@code deletedById}. The content is never sent
 * to clients again (APIs return a tombstone), but the row is retained so replies, receipts and moderation
 * reports stay consistent. Editing keeps the first version in {@code originalContent} and counts edits.</p>
 */
@Entity
@Table(name = "messages",
        uniqueConstraints = @UniqueConstraint(name = "uk_messages_sender_client_id", columnNames = {"sender_id", "client_message_id"}),
        indexes = {
                @Index(name = "idx_messages_conversation_id", columnList = "conversation_id, id"),
                @Index(name = "idx_messages_room_id", columnList = "room_id, id"),
                @Index(name = "idx_messages_created_at", columnList = "created_at")
        })
public class Message extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id", foreignKey = @ForeignKey(name = "fk_messages_conversation"))
    private Conversation conversation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "room_id", foreignKey = @ForeignKey(name = "fk_messages_room"))
    private ChatRoom room;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sender_id", nullable = false, foreignKey = @ForeignKey(name = "fk_messages_sender"))
    private User sender;

    @Column(columnDefinition = "TEXT")
    private String content;

    /** Idempotency key supplied by the client; unique per sender. */
    @Column(name = "client_message_id", length = 64)
    private String clientMessageId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reply_to_id", foreignKey = @ForeignKey(name = "fk_messages_reply_to"))
    private Message replyTo;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "attachment_id", foreignKey = @ForeignKey(name = "fk_messages_attachment"))
    private Attachment attachment;

    /** Aggregate status: direct chat = the recipient's status; room = lowest status across recipients. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private MessageStatus status = MessageStatus.SENT;

    @Column(name = "edited_at")
    private Instant editedAt;

    @Column(name = "edit_count", nullable = false)
    private int editCount = 0;

    @Column(name = "original_content", columnDefinition = "TEXT")
    private String originalContent;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "deleted_by_id")
    private Long deletedById;

    public Conversation getConversation() { return conversation; }
    public void setConversation(Conversation conversation) { this.conversation = conversation; }
    public ChatRoom getRoom() { return room; }
    public void setRoom(ChatRoom room) { this.room = room; }
    public User getSender() { return sender; }
    public void setSender(User sender) { this.sender = sender; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getClientMessageId() { return clientMessageId; }
    public void setClientMessageId(String clientMessageId) { this.clientMessageId = clientMessageId; }
    public Message getReplyTo() { return replyTo; }
    public void setReplyTo(Message replyTo) { this.replyTo = replyTo; }
    public Attachment getAttachment() { return attachment; }
    public void setAttachment(Attachment attachment) { this.attachment = attachment; }
    public MessageStatus getStatus() { return status; }
    public void setStatus(MessageStatus status) { this.status = status; }
    public Instant getEditedAt() { return editedAt; }
    public void setEditedAt(Instant editedAt) { this.editedAt = editedAt; }
    public int getEditCount() { return editCount; }
    public void setEditCount(int editCount) { this.editCount = editCount; }
    public String getOriginalContent() { return originalContent; }
    public void setOriginalContent(String originalContent) { this.originalContent = originalContent; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }
    public Long getDeletedById() { return deletedById; }
    public void setDeletedById(Long deletedById) { this.deletedById = deletedById; }
    public boolean isDeleted() { return deletedAt != null; }
    public boolean isRoomMessage() { return room != null; }
}
