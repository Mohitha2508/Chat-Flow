package com.chatflow.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "room_members",
        uniqueConstraints = @UniqueConstraint(name = "uk_room_members_room_user", columnNames = {"room_id", "user_id"}),
        indexes = @Index(name = "idx_room_members_user", columnList = "user_id"))
public class RoomMember extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "room_id", nullable = false, foreignKey = @ForeignKey(name = "fk_room_members_room"))
    private ChatRoom room;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, foreignKey = @ForeignKey(name = "fk_room_members_user"))
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RoomRole role = RoomRole.MEMBER;

    /** Highest message id this member has read; unread count is one indexed range count. */
    @Column(name = "last_read_message_id", nullable = false)
    private long lastReadMessageId = 0L;

    public ChatRoom getRoom() { return room; }
    public void setRoom(ChatRoom room) { this.room = room; }
    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }
    public RoomRole getRole() { return role; }
    public void setRole(RoomRole role) { this.role = role; }
    public long getLastReadMessageId() { return lastReadMessageId; }
    public void setLastReadMessageId(long lastReadMessageId) { this.lastReadMessageId = lastReadMessageId; }
}
