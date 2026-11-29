package com.chatflow.websocket;

import com.chatflow.config.ChatFlowProperties;
import com.chatflow.service.MetricsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WebSocketSessionManagerTest {

    private WebSocketSessionManager manager;

    @BeforeEach
    void setUp() {
        ChatFlowProperties.Websocket ws = new ChatFlowProperties.Websocket(List.of("http://x"), 65536, 1000, 1024, 90,
                30000, 3, 1, 1, 10, 10);
        ChatFlowProperties props = new ChatFlowProperties(null, ws, null, null);
        manager = new WebSocketSessionManager(props, new MetricsService());
    }

    private static ClientConnection conn(String id, long userId) {
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.isOpen()).thenReturn(true);
        when(s.getId()).thenReturn(id);
        return new ClientConnection(id, userId, "u" + userId, "User " + userId, "http-" + id, s, 10, 10);
    }

    @Test
    void firstAndLastConnectionOfAUserAreDetectedExactlyOnce() {
        ClientConnection a1 = conn("a1", 1);
        ClientConnection a2 = conn("a2", 1);
        assertThat(manager.register(a1)).isEqualTo(WebSocketSessionManager.RegisterResult.FIRST_FOR_USER);
        assertThat(manager.register(a2)).isEqualTo(WebSocketSessionManager.RegisterResult.ADDITIONAL);
        assertThat(manager.sessionCount(1)).isEqualTo(2);
        assertThat(manager.unregister(a1)).isFalse();
        assertThat(manager.hasSessions(1)).isTrue();
        assertThat(manager.unregister(a2)).isTrue();
        assertThat(manager.hasSessions(1)).isFalse();
        assertThat(manager.unregister(a2)).isFalse(); // idempotent
    }

    @Test
    void duplicateSessionIdIsRefused() {
        ClientConnection a = conn("same", 1);
        ClientConnection b = conn("same", 2);
        manager.register(a);
        assertThat(manager.register(b)).isEqualTo(WebSocketSessionManager.RegisterResult.DUPLICATE);
        assertThat(manager.connectionCount()).isEqualTo(1);
        assertThat(manager.hasSessions(2)).isFalse();
    }

    @Test
    void perUserConnectionLimitIsEnforced() {
        for (int i = 0; i < 3; i++) manager.register(conn("c" + i, 7));
        assertThat(manager.register(conn("c3", 7))).isEqualTo(WebSocketSessionManager.RegisterResult.LIMIT_EXCEEDED);
        assertThat(manager.sessionCount(7)).isEqualTo(3);
        assertThat(manager.connectionCount()).isEqualTo(3);
    }

    @Test
    void sendToUserWritesToEveryConnectionOfThatUserOnly() throws IOException {
        ClientConnection a1 = conn("a1", 1), a2 = conn("a2", 1), b = conn("b", 2);
        manager.register(a1);
        manager.register(a2);
        manager.register(b);
        TextMessage msg = new TextMessage("{}");
        assertThat(manager.sendToUser(1, msg)).isEqualTo(2);
        verify(a1.session()).sendMessage(msg);
        verify(a2.session()).sendMessage(msg);
        verify(b.session(), never()).sendMessage(any());
    }

    @Test
    void concurrentConnectAndDisconnectKeepsPresenceConsistent() throws Exception {
        ChatFlowProperties.Websocket ws = new ChatFlowProperties.Websocket(List.of("http://x"), 65536, 1000, 1024, 90,
                30000, 10_000, 1, 1, 10, 10);
        WebSocketSessionManager m = new WebSocketSessionManager(new ChatFlowProperties(null, ws, null, null), new MetricsService());
        int threads = 16, perThread = 500;
        AtomicInteger firsts = new AtomicInteger(), lasts = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int tt = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < perThread; i++) {
                    ClientConnection c = conn("t" + tt + "-" + i, 42);
                    if (m.register(c) == WebSocketSessionManager.RegisterResult.FIRST_FOR_USER) firsts.incrementAndGet();
                    if (m.unregister(c)) lasts.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (var f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        // Every "user came online" transition is matched by exactly one "went offline" transition.
        assertThat(firsts.get()).isEqualTo(lasts.get()).isPositive();
        assertThat(m.hasSessions(42)).isFalse();
        assertThat(m.connectionCount()).isZero();
    }
}
