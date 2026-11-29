package com.chatflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.UUID;

/**
 * All integration tests share one application context: a real embedded Tomcat on a random port
 * (needed for WebSocket handshakes) backed by an in-memory H2 database in MySQL mode.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    @LocalServerPort
    protected int port;

    protected static String unique(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    protected TestClient newUser(String prefix) {
        return TestClient.registered(port, unique(prefix));
    }

    protected long conversationBetween(TestClient a, TestClient b) {
        return a.ok(a.post("/api/conversations", Map.of("userId", b.userId))).get("id").asLong();
    }

    protected JsonNode sendRest(TestClient c, long conversationId, String text) {
        return c.ok(c.post("/api/conversations/" + conversationId + "/messages",
                Map.of("content", text, "clientMessageId", UUID.randomUUID().toString())));
    }

    protected long createRoom(TestClient owner, String visibility) {
        return owner.ok(owner.post("/api/rooms", Map.of("name", unique("room"), "description", "test room",
                "visibility", visibility))).get("id").asLong();
    }
}
