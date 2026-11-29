package com.chatflow.dto;

import com.chatflow.entity.Role;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class AdminDtos {
    private AdminDtos() { }

    public record DashboardDto(long totalUsers, long onlineUsers, long activeConnections, long totalMessages,
                               long messagesToday, long activeRooms, long openReports, long deletedMessages,
                               List<ReportDto> recentReports) { }

    public record AdminUserDto(Long id, String username, String email, String displayName, String role,
                               boolean enabled, boolean online, int activeConnections,
                               Instant lastSeenAt, Instant createdAt) { }

    public record ReportDto(Long id, Long messageId, String messageContent, boolean messageDeleted,
                            Long senderId, String senderUsername, Long reporterId, String reporterUsername,
                            String reason, String status, Instant createdAt, Instant resolvedAt) { }

    public record ResolveReportRequest(@NotNull Action action) {
        public enum Action { DISMISS, DELETE_MESSAGE }
    }

    public record UpdateUserStatusRequest(@NotNull Boolean enabled) { }

    public record UpdateUserRoleRequest(@NotNull Role role) { }

    /** Runtime statistics; every number is measured in this process, nothing is estimated. */
    public record StatisticsDto(Instant serverTime, long uptimeSeconds,
                                List<DailyCount> messagesPerDay,
                                Map<String, Object> websocket,
                                Map<String, Object> latency,
                                Map<String, Object> jvm,
                                Map<String, Object> database) { }

    public record DailyCount(String date, long count) { }
}
