package com.chatflow.service;

import com.chatflow.dto.AdminDtos.AdminUserDto;
import com.chatflow.dto.AdminDtos.DailyCount;
import com.chatflow.dto.AdminDtos.DashboardDto;
import com.chatflow.dto.AdminDtos.ReportDto;
import com.chatflow.dto.AdminDtos.ResolveReportRequest;
import com.chatflow.dto.AdminDtos.StatisticsDto;
import com.chatflow.dto.PageResponse;
import com.chatflow.entity.MessageReport;
import com.chatflow.entity.ReportStatus;
import com.chatflow.entity.Role;
import com.chatflow.entity.User;
import com.chatflow.exception.ApiException;
import com.chatflow.repository.ChatRoomRepository;
import com.chatflow.repository.MessageReportRepository;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.UserRepository;
import com.chatflow.service.ChatEvents.UserDisabled;
import com.chatflow.util.TextUtils;
import com.chatflow.websocket.ClientConnection;
import com.chatflow.websocket.RoomSessionManager;
import com.chatflow.websocket.WebSocketSessionManager;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AdminService {

    private final UserRepository users;
    private final MessageRepository messages;
    private final ChatRoomRepository rooms;
    private final MessageReportRepository reports;
    private final MessageService messageService;
    private final AuthService authService;
    private final WebSocketSessionManager sessions;
    private final RoomSessionManager roomSessions;
    private final MetricsService metrics;
    private final ApplicationEventPublisher events;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final ThreadPoolTaskExecutor fanout;

    public AdminService(UserRepository users, MessageRepository messages, ChatRoomRepository rooms,
                        MessageReportRepository reports, MessageService messageService, AuthService authService,
                        WebSocketSessionManager sessions, RoomSessionManager roomSessions, MetricsService metrics,
                        ApplicationEventPublisher events, DataSource dataSource, JdbcTemplate jdbc,
                        @Qualifier("wsBroadcastExecutor") ThreadPoolTaskExecutor fanout) {
        this.users = users;
        this.messages = messages;
        this.rooms = rooms;
        this.reports = reports;
        this.messageService = messageService;
        this.authService = authService;
        this.sessions = sessions;
        this.roomSessions = roomSessions;
        this.metrics = metrics;
        this.events = events;
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.fanout = fanout;
    }

    @Transactional(readOnly = true)
    public DashboardDto dashboard() {
        Instant startOfDay = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
        List<ReportDto> recent = reports.findByStatusFetched(ReportStatus.OPEN,
                PageRequest.of(0, 5, Sort.by(Sort.Direction.DESC, "createdAt"))).map(this::report).getContent();
        return new DashboardDto(users.count(), sessions.onlineUserCount(), sessions.connectionCount(),
                messages.count(), messages.countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(startOfDay, Instant.now().plusSeconds(60)),
                rooms.countByDeletedAtIsNull(), reports.countByStatus(ReportStatus.OPEN),
                messages.countByDeletedAtIsNotNull(), recent);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminUserDto> users(String q, int page, int size) {
        String term = TextUtils.trimToNull(q);
        return PageResponse.of(users.adminSearch(term == null ? null : TextUtils.containsPattern(term),
                PageRequest.of(page, Math.min(size, 100), Sort.by("id"))), u -> new AdminUserDto(
                u.getId(), u.getUsername(), u.getEmail(), u.getDisplayName(), u.getRole().name(), u.isEnabled(),
                sessions.hasSessions(u.getId()), sessions.sessionCount(u.getId()), u.getLastSeenAt(), u.getCreatedAt()));
    }

    @Transactional
    public void setEnabled(long adminId, long userId, boolean enabled) {
        if (adminId == userId) throw ApiException.badRequest("You cannot disable your own account");
        User u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        u.setEnabled(enabled);
        if (!enabled) {
            authService.revokeSessions(userId);
            events.publishEvent(new UserDisabled(userId));
        }
    }

    @Transactional
    public void setRole(long adminId, long userId, Role role) {
        if (adminId == userId && role != Role.ADMIN) throw ApiException.badRequest("You cannot remove your own admin role");
        User u = users.findById(userId).orElseThrow(() -> ApiException.notFound("User"));
        u.setRole(role);
        // Role changes take effect at the next login; revoke so it applies immediately.
        authService.revokeSessions(userId);
    }

    @Transactional(readOnly = true)
    public PageResponse<ReportDto> reports(ReportStatus status, int page, int size) {
        return PageResponse.of(reports.findByStatusFetched(status,
                PageRequest.of(page, Math.min(size, 100), Sort.by(Sort.Direction.DESC, "createdAt"))), this::report);
    }

    @Transactional
    public ReportDto resolve(long reportId, long adminId, ResolveReportRequest.Action action) {
        MessageReport r = reports.findById(reportId).orElseThrow(() -> ApiException.notFound("Report"));
        if (action == ResolveReportRequest.Action.DELETE_MESSAGE) {
            messageService.delete(r.getMessage().getId(), adminId, true);
            r.setStatus(ReportStatus.RESOLVED);
        } else {
            r.setStatus(ReportStatus.DISMISSED);
        }
        r.setResolvedAt(Instant.now());
        r.setResolvedById(adminId);
        return report(r);
    }

    public List<Map<String, Object>> connections() {
        List<Map<String, Object>> out = new ArrayList<>();
        sessions.all().stream().sorted(Comparator.comparing(ClientConnection::connectedAt)).limit(500).forEach(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sessionId", c.id());
            m.put("userId", c.userId());
            m.put("username", c.username());
            m.put("connectedAt", c.connectedAt());
            m.put("idleMs", c.idleMillis());
            out.add(m);
        });
        return out;
    }

    @Transactional(readOnly = true)
    public StatisticsDto statistics() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<DailyCount> perDay = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            Instant from = d.atStartOfDay().toInstant(ZoneOffset.UTC);
            Instant to = d.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
            perDay.add(new DailyCount(d.toString(), messages.countByCreatedAtGreaterThanEqualAndCreatedAtLessThan(from, to)));
        }

        Map<String, Object> ws = new LinkedHashMap<>();
        ws.put("activeConnections", sessions.connectionCount());
        ws.put("onlineUsers", sessions.onlineUserCount());
        ws.put("cachedRooms", roomSessions.cachedRooms());
        ws.put("fanoutPoolActive", fanout.getActiveCount());
        ws.put("fanoutPoolSize", fanout.getPoolSize());
        ws.put("fanoutQueueDepth", fanout.getThreadPoolExecutor().getQueue().size());
        ws.putAll(metrics.counters());

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("heapUsedMb", mem.getHeapMemoryUsage().getUsed() / (1024 * 1024));
        jvm.put("heapCommittedMb", mem.getHeapMemoryUsage().getCommitted() / (1024 * 1024));
        jvm.put("heapMaxMb", mem.getHeapMemoryUsage().getMax() / (1024 * 1024));
        jvm.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        jvm.put("availableProcessors", os.getAvailableProcessors());
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            // The MXBean returns a negative value until it has a first sample; report it as unavailable.
            double process = sun.getProcessCpuLoad();
            double system = sun.getCpuLoad();
            jvm.put("processCpuLoadPct", process < 0 ? null : Math.round(process * 1000) / 10.0);
            jvm.put("systemCpuLoadPct", system < 0 ? null : Math.round(system * 1000) / 10.0);
        }

        Map<String, Object> db = new LinkedHashMap<>();
        long t0 = System.nanoTime();
        jdbc.queryForObject("SELECT 1", Integer.class);
        db.put("probeQueryMs", Math.round((System.nanoTime() - t0) / 10_000.0) / 100.0);
        if (dataSource instanceof HikariDataSource hikari && hikari.getHikariPoolMXBean() != null) {
            HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
            db.put("poolName", hikari.getPoolName());
            db.put("maxPoolSize", hikari.getMaximumPoolSize());
            db.put("activeConnections", pool.getActiveConnections());
            db.put("idleConnections", pool.getIdleConnections());
            db.put("totalConnections", pool.getTotalConnections());
            db.put("threadsAwaitingConnection", pool.getThreadsAwaitingConnection());
        }
        return new StatisticsDto(Instant.now(), metrics.uptimeSeconds(), perDay, ws, metrics.latencies(), jvm, db);
    }

    private ReportDto report(MessageReport r) {
        var m = r.getMessage();
        return new ReportDto(r.getId(), m.getId(), m.getContent(), m.isDeleted(), m.getSender().getId(),
                m.getSender().getUsername(), r.getReporter().getId(), r.getReporter().getUsername(), r.getReason(),
                r.getStatus().name(), r.getCreatedAt(), r.getResolvedAt());
    }
}
