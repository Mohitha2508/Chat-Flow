package com.chatflow.entity;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "chat_rooms",
        uniqueConstraints = @UniqueConstraint(name = "uk_rooms_name", columnNames = "name"),
        indexes = {
                @Index(name = "idx_rooms_visibility", columnList = "visibility, deleted_at"),
                @Index(name = "idx_rooms_last_message", columnList = "last_message_at")
        })
public class ChatRoom extends BaseEntity {

    @Column(nullable = false, length = 64)
    private String name;

    @Column(length = 500)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RoomVisibility visibility = RoomVisibility.PUBLIC;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false, foreignKey = @ForeignKey(name = "fk_rooms_owner"))
    private User owner;

    @Column(name = "last_message_at")
    private Instant lastMessageAt;

    /** Soft delete: deleted rooms keep their history for audit but are hidden and closed. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public RoomVisibility getVisibility() { return visibility; }
    public void setVisibility(RoomVisibility visibility) { this.visibility = visibility; }
    public User getOwner() { return owner; }
    public void setOwner(User owner) { this.owner = owner; }
    public Instant getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(Instant lastMessageAt) { this.lastMessageAt = lastMessageAt; }
    public Instant getDeletedAt() { return deletedAt; }
    public void setDeletedAt(Instant deletedAt) { this.deletedAt = deletedAt; }
    public boolean isDeleted() { return deletedAt != null; }
}
