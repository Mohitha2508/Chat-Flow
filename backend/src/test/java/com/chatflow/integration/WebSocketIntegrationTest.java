package com.chatflow.integration;

import com.chatflow.entity.MessageStatus;
import com.chatflow.repository.MessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.http.WebSocketHandshakeException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** End-to-end tests over a real WebSocket connection against the embedded server. */
class WebSocketIntegrationTest extends IntegrationTestBase {

    @Autowired
    MessageRepository messages;

    private static String cid() {
        return UUID.randomUUID().toString();
    }

    @Test
    void handshakeWithoutAuthenticatedSessionIsRejected() {
        assertThatThrownBy(() -> WsClient.connect(port, null, TestClient.ORIGIN))
                .isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e.getCause()).getResponse().statusCode()).isEqualTo(401));
    }

    @Test
    void handshakeFromForeignOriginIsRejected() {
        TestClient a = newUser("origin");
        assertThatThrownBy(() -> a.ws("http://evil.example"))
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .satisfies(e -> assertThat(((WebSocketHandshakeException) e.getCause()).getResponse().statusCode()).isEqualTo(403));
    }

    @Test
    void privateMessageIsPersistedAcknowledgedAndDeliveredInRealTime() {
        TestClient alice = newUser("alice");
        TestClient bob = newUser("bob");
        WsClient wa = alice.ws();
        WsClient wb = bob.ws();
        String clientId = cid();

        wa.send(Map.of("type", "PRIVATE_MESSAGE", "recipientId", bob.userId, "content", "Hello Bob!", "clientMessageId", clientId));

        JsonNode ack = wa.awaitType("MESSAGE_ACK", 5000);
        assertThat(ack.get("clientMessageId").asText()).isEqualTo(clientId);
        assertThat(ack.get("status").asText()).isEqualTo("SENT");
        assertThat(ack.get("duplicate").asBoolean()).isFalse();
        long messageId = ack.get("messageId").asLong();

        JsonNode incoming = wb.awaitType("CHAT_MESSAGE", 5000);
        assertThat(incoming.get("messageId").asLong()).isEqualTo(messageId);
        assertThat(incoming.get("senderId").asLong()).isEqualTo(alice.userId); // server-assigned identity
        assertThat(incoming.get("content").asText()).isEqualTo("Hello Bob!");
        assertThat(incoming.get("timestamp").asText()).isNotBlank();

        long conversationId = incoming.get("conversationId").asLong();
        JsonNode history = bob.ok(bob.get("/api/conversations/" + conversationId + "/messages"));
        assertThat(history.get("items").get(0).get("messageId").asLong()).isEqualTo(messageId);
        wa.close();
        wb.close();
    }

    @Test
    void clientCannotSpoofSenderOrSendUnknownFields() {
        TestClient alice = newUser("spoof");
        TestClient bob = newUser("victim");
        long conv = conversationBetween(alice, bob);
        WsClient wa = alice.ws();
        wa.send(Map.of("type", "CHAT_MESSAGE", "conversationId", conv, "senderId", bob.userId,
                "content", "fake", "clientMessageId", cid()));
        JsonNode err = wa.awaitType("ERROR", 5000);
        assertThat(err.get("code").asText()).isEqualTo("INVALID_JSON");

        wa.send(Map.of("type", "NOT_A_TYPE"));
        assertThat(wa.awaitType("ERROR", 5000).get("code").asText()).isEqualTo("UNKNOWN_TYPE");

        wa.sendRaw("this is not json");
        assertThat(wa.awaitType("ERROR", 5000).get("code").asText()).isEqualTo("INVALID_JSON");
        wa.close();
    }

    @Test
    void nonParticipantCannotSendToConversation() {
        TestClient alice = newUser("pa");
        TestClient bob = newUser("pb");
        TestClient eve = newUser("eve");
        long conv = conversationBetween(alice, bob);
        WsClient we = eve.ws();
        String clientId = cid();
        we.send(Map.of("type", "CHAT_MESSAGE", "conversationId", conv, "content", "intrude", "clientMessageId", clientId));
        JsonNode err = we.awaitType("ERROR", 5000);
        assertThat(err.get("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(err.get("clientMessageId").asText()).isEqualTo(clientId);
        assertThat(messages.findBySenderIdAndClientMessageId(eve.userId, clientId)).isEmpty();
        we.close();
    }

    @Test
    void deliveryAndReadReceiptsRequireExplicitAcknowledgement() {
        TestClient alice = newUser("ra");
        TestClient bob = newUser("rb");
        long conv = conversationBetween(alice, bob);
        WsClient wa = alice.ws();
        WsClient wb = bob.ws();

        wa.send(Map.of("type", "CHAT_MESSAGE", "conversationId", conv, "content", "receipt me", "clientMessageId", cid()));
        long id = wa.awaitType("MESSAGE_ACK", 5000).get("messageId").asLong();
        wb.awaitType("CHAT_MESSAGE", 5000);

        // The socket write succeeded, but without an ack the message must still be SENT.
        wa.assertNone(n -> "MESSAGE_DELIVERED".equals(n.path("type").asText()), 500);
        assertThat(messages.findById(id).orElseThrow().getStatus()).isEqualTo(MessageStatus.SENT);

        wb.send(Map.of("type", "MESSAGE_DELIVERED", "messageIds", List.of(id)));
        JsonNode delivered = wa.awaitType("MESSAGE_DELIVERED", 5000);
        assertThat(delivered.get("messageId").asLong()).isEqualTo(id);
        assertThat(delivered.get("status").asText()).isEqualTo("DELIVERED");
        assertThat(delivered.get("userId").asLong()).isEqualTo(bob.userId);

        wb.send(Map.of("type", "MESSAGE_READ", "messageId", id));
        JsonNode read = wa.awaitType("MESSAGE_READ", 5000);
        assertThat(read.get("status").asText()).isEqualTo("READ");
        assertThat(messages.findById(id).orElseThrow().getStatus()).isEqualTo(MessageStatus.READ);

        JsonNode receipts = alice.ok(alice.get("/api/messages/" + id + "/receipts"));
        assertThat(receipts.get(0).get("status").asText()).isEqualTo("READ");
        assertThat(receipts.get(0).get("deliveredAt").isNull()).isFalse();
        // Only the sender may view receipts.
        assertThat(bob.get("/api/messages/" + id + "/receipts").status()).isEqualTo(403);
        wa.close();
        wb.close();
    }

    @Test
    void duplicateSubmissionWithSameIdempotencyKeyCreatesOneMessage() {
        TestClient alice = newUser("ia");
        TestClient bob = newUser("ib");
        long conv = conversationBetween(alice, bob);
        WsClient wa = alice.ws();
        String clientId = cid();
        Map<String, Object> frame = Map.of("type", "CHAT_MESSAGE", "conversationId", conv, "content", "once", "clientMessageId", clientId);
        wa.send(frame);
        JsonNode first = wa.awaitType("MESSAGE_ACK", 5000);
        wa.send(frame);
        JsonNode second = wa.awaitType("MESSAGE_ACK", 5000);
        assertThat(second.get("messageId").asLong()).isEqualTo(first.get("messageId").asLong());
        assertThat(second.get("duplicate").asBoolean()).isTrue();
        JsonNode history = alice.ok(alice.get("/api/conversations/" + conv + "/messages"));
        assertThat(history.get("items").size()).isEqualTo(1);
        wa.close();
    }

    @Test
    void roomMessagesReachMembersOnly() {
        TestClient owner = newUser("ro");
        TestClient member = newUser("rm");
        TestClient outsider = newUser("rx");
        long room = createRoom(owner, "PUBLIC");
        member.ok(member.post("/api/rooms/" + room + "/join", null));

        WsClient wo = owner.ws();
        WsClient wm = member.ws();
        WsClient wx = outsider.ws();

        wo.send(Map.of("type", "CHAT_MESSAGE", "roomId", room, "content", "members only", "clientMessageId", cid()));
        JsonNode got = wm.awaitType("CHAT_MESSAGE", 5000);
        assertThat(got.get("roomId").asLong()).isEqualTo(room);
        wx.assertNone(n -> "CHAT_MESSAGE".equals(n.path("type").asText()), 700);

        wx.send(Map.of("type", "CHAT_MESSAGE", "roomId", room, "content", "let me in", "clientMessageId", cid()));
        assertThat(wx.awaitType("ERROR", 5000).get("code").asText()).isEqualTo("FORBIDDEN");
        assertThat(outsider.get("/api/rooms/" + room + "/messages").status()).isEqualTo(403);

        // After joining over the socket the outsider receives room traffic.
        wx.send(Map.of("type", "JOIN_ROOM", "roomId", room));
        wx.await(n -> "JOIN_ROOM".equals(n.path("type").asText()) && n.path("userId").asLong() == outsider.userId, 5000);
        wo.send(Map.of("type", "CHAT_MESSAGE", "roomId", room, "content", "welcome", "clientMessageId", cid()));
        assertThat(wx.awaitType("CHAT_MESSAGE", 5000).get("content").asText()).isEqualTo("welcome");
        wo.close();
        wm.close();
        wx.close();
    }

    @Test
    void groupReceiptAggregatesAcrossAllRecipients() {
        TestClient owner = newUser("go");
        TestClient m1 = newUser("g1");
        TestClient m2 = newUser("g2");
        long room = createRoom(owner, "PUBLIC");
        m1.ok(m1.post("/api/rooms/" + room + "/join", null));
        m2.ok(m2.post("/api/rooms/" + room + "/join", null));
        WsClient wo = owner.ws();
        WsClient w1 = m1.ws();
        WsClient w2 = m2.ws();

        wo.send(Map.of("type", "CHAT_MESSAGE", "roomId", room, "content", "group", "clientMessageId", cid()));
        long id = wo.awaitType("MESSAGE_ACK", 5000).get("messageId").asLong();
        w1.awaitType("CHAT_MESSAGE", 5000);
        w2.awaitType("CHAT_MESSAGE", 5000);

        // One of two recipients acknowledged: the aggregate is unchanged, so the sender is not notified.
        w1.send(Map.of("type", "MESSAGE_DELIVERED", "messageId", id));
        wo.assertNone(n -> "MESSAGE_DELIVERED".equals(n.path("type").asText()), 800);
        assertThat(messages.findById(id).orElseThrow().getStatus()).isEqualTo(MessageStatus.SENT);

        w2.send(Map.of("type", "MESSAGE_DELIVERED", "messageId", id));
        JsonNode full = wo.awaitType("MESSAGE_DELIVERED", 5000);
        assertThat(full.get("messageId").asLong()).isEqualTo(id);
        assertThat(full.get("status").asText()).isEqualTo("DELIVERED");
        assertThat(messages.findById(id).orElseThrow().getStatus()).isEqualTo(MessageStatus.DELIVERED);

        // Both read it: READ aggregate; per-recipient details stay available via "message info".
        w1.send(Map.of("type", "MESSAGE_READ", "messageId", id));
        w2.send(Map.of("type", "MESSAGE_READ", "messageId", id));
        assertThat(wo.awaitType("MESSAGE_READ", 5000).get("status").asText()).isEqualTo("READ");
        assertThat(owner.ok(owner.get("/api/messages/" + id + "/receipts")).size()).isEqualTo(2);
        wo.close();
        w1.close();
        w2.close();
    }

    @Test
    void presenceHandlesMultipleSessionsPerUser() {
        TestClient observer = newUser("obs");
        TestClient multi = newUser("multi");
        WsClient wo = observer.ws();

        WsClient tab1 = multi.ws();
        wo.await(n -> "USER_ONLINE".equals(n.path("type").asText()) && n.path("userId").asLong() == multi.userId, 5000);
        WsClient tab2 = multi.ws();
        wo.assertNone(n -> "USER_ONLINE".equals(n.path("type").asText()) && n.path("userId").asLong() == multi.userId, 500);
        assertThat(observer.ok(observer.get("/api/users/" + multi.userId)).get("online").asBoolean()).isTrue();

        tab1.close();
        tab1.awaitClose(5000);
        wo.assertNone(n -> "USER_OFFLINE".equals(n.path("type").asText()) && n.path("userId").asLong() == multi.userId, 700);
        assertThat(observer.ok(observer.get("/api/users/" + multi.userId)).get("online").asBoolean()).isTrue();

        tab2.close();
        JsonNode off = wo.await(n -> "USER_OFFLINE".equals(n.path("type").asText()) && n.path("userId").asLong() == multi.userId, 5000);
        assertThat(off.get("lastSeenAt").asText()).isNotBlank();
        assertThat(observer.ok(observer.get("/api/users/" + multi.userId)).get("online").asBoolean()).isFalse();
        wo.close();
    }

    @Test
    void typingIndicatorIsRelayedToOtherParticipantOnly() {
        TestClient alice = newUser("ta");
        TestClient bob = newUser("tb");
        long conv = conversationBetween(alice, bob);
        WsClient wa = alice.ws();
        WsClient wb = bob.ws();
        wa.send(Map.of("type", "TYPING_START", "conversationId", conv));
        JsonNode typing = wb.awaitType("TYPING_START", 5000);
        assertThat(typing.get("userId").asLong()).isEqualTo(alice.userId);
        assertThat(typing.get("conversationId").asLong()).isEqualTo(conv);
        wa.send(Map.of("type", "TYPING_STOP", "conversationId", conv));
        wb.awaitType("TYPING_STOP", 5000);
        wa.assertNone(n -> n.path("type").asText().startsWith("TYPING"), 400);
        wa.close();
        wb.close();
    }

    @Test
    void offlineRecipientReceivesUndeliveredMessagesOnConnect() {
        TestClient alice = newUser("oa");
        TestClient bob = newUser("ob");
        long conv = conversationBetween(alice, bob);
        long id = sendRest(alice, conv, "while you were away").get("messageId").asLong();

        WsClient wb = bob.ws();
        JsonNode replay = wb.await(n -> "CHAT_MESSAGE".equals(n.path("type").asText()) && n.path("messageId").asLong() == id, 5000);
        assertThat(replay.get("replay").asBoolean()).isTrue();
        wb.send(Map.of("type", "MESSAGE_DELIVERED", "messageId", id));
        wb.close();
        wb.awaitClose(5000);

        // Once acknowledged, it is not replayed again.
        WsClient again = bob.ws();
        again.assertNone(n -> "CHAT_MESSAGE".equals(n.path("type").asText()) && n.path("messageId").asLong() == id, 800);
        again.close();
    }

    @Test
    void heartbeatIsAnswered() {
        TestClient a = newUser("hb");
        WsClient w = a.ws();
        w.send(Map.of("type", "HEARTBEAT", "clientTime", 42));
        JsonNode hb = w.awaitType("HEARTBEAT", 5000);
        assertThat(hb.get("clientTime").asLong()).isEqualTo(42);
        assertThat(hb.get("serverTime").asText()).isNotBlank();
        w.close();
    }

    @Test
    void logoutClosesOpenWebSockets() {
        TestClient a = newUser("wslogout");
        WsClient w = a.ws();
        a.post("/api/auth/logout", null);
        // 4401 = our session-destroyed listener; 1008 = Tomcat closing sockets bound to an invalidated
        // authenticated HTTP session (whichever runs first). Either way the socket must not survive logout.
        assertThat(w.awaitClose(5000)).isIn(4401, 1008);
        assertThat(a.get("/api/auth/me").status()).isEqualTo(401);
    }

    @Test
    void oversizedFrameClosesTheConnection() {
        TestClient a = newUser("big");
        WsClient w = a.ws();
        w.sendRaw("{\"type\":\"HEARTBEAT\",\"x\":\"" + "x".repeat(70_000) + "\"}");
        assertThat(w.awaitClose(5000)).isEqualTo(1009);
    }

    @Test
    void concurrentSendersInOneRoomAreAllPersistedAndDelivered() throws Exception {
        int clients = 8;
        int perClient = 25;
        TestClient owner = newUser("co");
        long room = createRoom(owner, "PUBLIC");
        List<TestClient> users = new ArrayList<>();
        users.add(owner);
        for (int i = 1; i < clients; i++) {
            TestClient u = newUser("c" + i);
            u.ok(u.post("/api/rooms/" + room + "/join", null));
            users.add(u);
        }
        List<WsClient> sockets = new ArrayList<>();
        for (TestClient u : users) sockets.add(u.ws());

        ExecutorService pool = Executors.newFixedThreadPool(clients);
        List<Future<?>> futures = new ArrayList<>();
        for (WsClient s : sockets) {
            futures.add(pool.submit(() -> {
                for (int j = 0; j < perClient; j++) {
                    s.send(Map.of("type", "CHAT_MESSAGE", "roomId", room, "content", "m" + j, "clientMessageId", cid()));
                }
            }));
        }
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        int expected = clients * perClient;
        long deadline = System.currentTimeMillis() + 20_000;
        for (WsClient s : sockets) {
            while (s.count("CHAT_MESSAGE") < expected && System.currentTimeMillis() < deadline) Thread.sleep(25);
            assertThat(s.count("CHAT_MESSAGE")).isEqualTo(expected);
            assertThat(s.count("MESSAGE_ACK")).isEqualTo(perClient);
        }
        long stored = owner.ok(owner.get("/api/rooms/" + room)).get("lastMessage").get("messageId").asLong();
        assertThat(stored).isPositive();
        long total = 0;
        Long before = null;
        do {
            JsonNode page = owner.ok(owner.get("/api/rooms/" + room + "/messages?size=100" + (before == null ? "" : "&before=" + before)));
            total += page.get("items").size();
            before = page.get("hasMore").asBoolean() ? page.get("nextCursor").asLong() : null;
        } while (before != null);
        assertThat(total).isEqualTo(expected);
        sockets.forEach(WsClient::close);
    }
}
