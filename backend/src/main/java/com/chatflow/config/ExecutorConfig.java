package com.chatflow.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * Thread model:
 * <ul>
 *   <li>Inbound frames run on Tomcat's NIO worker threads (server.tomcat.threads.max). Tomcat delivers
 *       frames of one session sequentially, so per-connection ordering is preserved.</li>
 *   <li>Validation + persistence happen on that inbound thread inside one short transaction.</li>
 *   <li>Fan-out (broadcast to N recipients), presence notifications, offline replay and audit writes run on
 *       this bounded pool: no thread per message, bounded queue, and CallerRunsPolicy as back-pressure when
 *       the queue is full (the inbound thread does the work, slowing that client down).</li>
 * </ul>
 */
@Configuration
public class ExecutorConfig {

    @Bean(name = "wsBroadcastExecutor", destroyMethod = "shutdown")
    public ThreadPoolTaskExecutor wsBroadcastExecutor(ChatFlowProperties props) {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setThreadNamePrefix("ws-fanout-");
        ex.setCorePoolSize(props.websocket().broadcastCoreThreads());
        ex.setMaxPoolSize(props.websocket().broadcastMaxThreads());
        ex.setQueueCapacity(props.websocket().broadcastQueueCapacity());
        ex.setKeepAliveSeconds(60);
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(10);
        ex.initialize();
        return ex;
    }
}
