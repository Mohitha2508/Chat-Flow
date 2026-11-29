package com.chatflow.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/** Typed view of every {@code chatflow.*} property in application.properties. */
@ConfigurationProperties(prefix = "chatflow")
public record ChatFlowProperties(Storage storage, Websocket websocket, Ratelimit ratelimit, Admin admin) {

    public record Storage(@DefaultValue("./data/uploads") String location,
                          @DefaultValue("10485760") long maxFileSizeBytes) { }

    public record Websocket(@DefaultValue("http://localhost:8080") List<String> allowedOrigins,
                            @DefaultValue("65536") int maxTextMessageBytes,
                            @DefaultValue("10000") int sendTimeLimitMs,
                            @DefaultValue("524288") int sendBufferLimitBytes,
                            @DefaultValue("90") int idleTimeoutSeconds,
                            @DefaultValue("30000") long staleCheckIntervalMs,
                            @DefaultValue("10") int maxSessionsPerUser,
                            @DefaultValue("8") int broadcastCoreThreads,
                            @DefaultValue("32") int broadcastMaxThreads,
                            @DefaultValue("20000") int broadcastQueueCapacity,
                            @DefaultValue("100") int offlineReplayLimit) { }

    public record Ratelimit(@DefaultValue("10") double wsMessagesPerSecond,
                            @DefaultValue("30") double wsBurst,
                            @DefaultValue("10") int loginAttemptsPerWindow,
                            @DefaultValue("300") long loginWindowSeconds,
                            @DefaultValue("20") int registerPerWindow,
                            @DefaultValue("3600") long registerWindowSeconds) { }

    public record Admin(String username, String email, String password) { }
}
