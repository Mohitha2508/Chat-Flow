package com.chatflow.entity;

import jakarta.persistence.*;

import java.time.Instant;

/** Audit record of a WebSocket connection (one row per connection). */
@Entity
@Table(name = "user_sessions",
        uniqueConstraints = @UniqueConstraint(name = "uk_user_sessions_ws_id", columnNames = "ws_session_id"),
        indexes = {
                @Index(name = "idx_user_sessions_user", columnList = "user_id, connected_at"),
                @Index(name = "idx_user_sessions_open", columnList = "disconnected_at")
        })
public class UserSession extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, foreignKey = @ForeignKey(name = "fk_user_sessions_user"))
    private User user;

    @Column(name = "ws_session_id", nullable = false, length = 64)
    private String wsSessionId;

    /** SHA-256 of the HTTP session id; the raw id is a credential and is never stored. */
    @Column(name = "http_session_hash", length = 64)
    private String httpSessionHash;

    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    @Column(name = "user_agent", length = 255)
    private String userAgent;

    @Column(name = "connected_at", nullable = false)
    private Instant connectedAt;

    @Column(name = "last_heartbeat_at")
    private Instant lastHeartbeatAt;

    @Column(name = "disconnected_at")
    private Instant disconnectedAt;

    @Column(name = "close_reason", length = 120)
    private String closeReason;

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }
    public String getWsSessionId() { return wsSessionId; }
    public void setWsSessionId(String wsSessionId) { this.wsSessionId = wsSessionId; }
    public String getHttpSessionHash() { return httpSessionHash; }
    public void setHttpSessionHash(String httpSessionHash) { this.httpSessionHash = httpSessionHash; }
    public String getIpAddress() { return ipAddress; }
    public void setIpAddress(String ipAddress) { this.ipAddress = ipAddress; }
    public String getUserAgent() { return userAgent; }
    public void setUserAgent(String userAgent) { this.userAgent = userAgent; }
    public Instant getConnectedAt() { return connectedAt; }
    public void setConnectedAt(Instant connectedAt) { this.connectedAt = connectedAt; }
    public Instant getLastHeartbeatAt() { return lastHeartbeatAt; }
    public void setLastHeartbeatAt(Instant lastHeartbeatAt) { this.lastHeartbeatAt = lastHeartbeatAt; }
    public Instant getDisconnectedAt() { return disconnectedAt; }
    public void setDisconnectedAt(Instant disconnectedAt) { this.disconnectedAt = disconnectedAt; }
    public String getCloseReason() { return closeReason; }
    public void setCloseReason(String closeReason) { this.closeReason = closeReason; }
}
