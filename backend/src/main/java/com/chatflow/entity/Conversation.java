package com.chatflow.entity;

import jakarta.persistence.*;

import java.time.Instant;

/** A one-to-one conversation. {@code directKey} = "minUserId:maxUserId" guarantees one per pair. */
@Entity
@Table(name = "conversations",
        uniqueConstraints = @UniqueConstraint(name = "uk_conversations_direct_key", columnNames = "direct_key"),
        indexes = @Index(name = "idx_conversations_last_message", columnList = "last_message_at"))
public class Conversation extends BaseEntity {

    @Column(name = "direct_key", nullable = false, length = 48)
    private String directKey;

    @Column(name = "last_message_at")
    private Instant lastMessageAt;

    public static String directKeyFor(long a, long b) {
        return Math.min(a, b) + ":" + Math.max(a, b);
    }

    public String getDirectKey() { return directKey; }
    public void setDirectKey(String directKey) { this.directKey = directKey; }
    public Instant getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(Instant lastMessageAt) { this.lastMessageAt = lastMessageAt; }
}
