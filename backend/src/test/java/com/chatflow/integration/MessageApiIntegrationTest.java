package com.chatflow.integration;

import com.chatflow.entity.Message;
import com.chatflow.entity.Role;
import com.chatflow.repository.MessageRepository;
import com.chatflow.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MessageApiIntegrationTest extends IntegrationTestBase {

    @Autowired
    MessageRepository messages;
    @Autowired
    UserRepository users;

    @Test
    void conversationIsPrivateToItsParticipants() {
        TestClient a = newUser("pa");
        TestClient b = newUser("pb");
        TestClient c = newUser("pc");
        long conv = conversationBetween(a, b);
        sendRest(a, conv, "secret");
        assertThat(b.get("/api/conversations/" + conv + "/messages").status()).isEqualTo(200);
        assertThat(c.get("/api/conversations/" + conv + "/messages").status()).isEqualTo(404);
        assertThat(c.get("/api/conversations/" + conv).status()).isEqualTo(404);
        assertThat(c.post("/api/conversations/" + conv + "/messages",
                Map.of("content", "x", "clientMessageId", UUID.randomUUID().toString())).status()).isEqualTo(404);
        // Opening the same pair again returns the same conversation.
        assertThat(conversationBetween(b, a)).isEqualTo(conv);
    }

    @Test
    void historyUsesKeysetPaginationNewestFirst() {
        TestClient a = newUser("ha");
        TestClient b = newUser("hb");
        long conv = conversationBetween(a, b);
        for (int i = 1; i <= 7; i++) sendRest(i % 2 == 0 ? b : a, conv, "msg " + i);

        JsonNode p1 = a.ok(a.get("/api/conversations/" + conv + "/messages?size=3"));
        assertThat(p1.get("items").size()).isEqualTo(3);
        assertThat(p1.get("items").get(0).get("content").asText()).isEqualTo("msg 7");
        assertThat(p1.get("hasMore").asBoolean()).isTrue();

        JsonNode p2 = a.ok(a.get("/api/conversations/" + conv + "/messages?size=3&before=" + p1.get("nextCursor").asLong()));
        assertThat(p2.get("items").get(0).get("content").asText()).isEqualTo("msg 4");

        JsonNode p3 = a.ok(a.get("/api/conversations/" + conv + "/messages?size=3&before=" + p2.get("nextCursor").asLong()));
        assertThat(p3.get("items").size()).isEqualTo(1);
        assertThat(p3.get("items").get(0).get("content").asText()).isEqualTo("msg 1");
        assertThat(p3.get("hasMore").asBoolean()).isFalse();

        String future = Instant.now().plus(1, ChronoUnit.HOURS).toString();
        JsonNode none = a.ok(a.get("/api/conversations/" + conv + "/messages?from=" + future));
        assertThat(none.get("items").size()).isZero();
    }

    @Test
    void unreadCountsFollowTheReadPointer() {
        TestClient a = newUser("ua");
        TestClient b = newUser("ub");
        long conv = conversationBetween(a, b);
        sendRest(a, conv, "one");
        long last = sendRest(a, conv, "two").get("messageId").asLong();

        JsonNode list = b.ok(b.get("/api/conversations"));
        assertThat(list.get(0).get("unreadCount").asLong()).isEqualTo(2);
        assertThat(list.get(0).get("lastMessage").get("content").asText()).isEqualTo("two");
        assertThat(a.ok(a.get("/api/conversations")).get(0).get("unreadCount").asLong()).isZero();

        JsonNode read = b.ok(b.post("/api/messages/" + last + "/read", null));
        assertThat(read.get("messagesMarked").asInt()).isEqualTo(2);
        assertThat(b.ok(b.get("/api/conversations")).get(0).get("unreadCount").asLong()).isZero();
        assertThat(messages.findById(last).orElseThrow().getStatus().name()).isEqualTo("READ");
    }

    @Test
    void onlyTheSenderCanEditAndEditsAreAudited() {
        TestClient a = newUser("ea");
        TestClient b = newUser("eb");
        long conv = conversationBetween(a, b);
        long id = sendRest(a, conv, "first version").get("messageId").asLong();

        assertThat(b.put("/api/messages/" + id, Map.of("content", "hijack")).status()).isEqualTo(403);
        JsonNode edited = a.ok(a.put("/api/messages/" + id, Map.of("content", "second version")));
        assertThat(edited.get("edited").asBoolean()).isTrue();
        assertThat(edited.get("content").asText()).isEqualTo("second version");
        a.ok(a.put("/api/messages/" + id, Map.of("content", "third version")));

        Message stored = messages.findById(id).orElseThrow();
        assertThat(stored.getOriginalContent()).isEqualTo("first version");
        assertThat(stored.getEditCount()).isEqualTo(2);
        assertThat(stored.getEditedAt()).isNotNull();
    }

    @Test
    void deleteIsSoftAndRestrictedToSenderModeratorsOrAdmins() {
        TestClient a = newUser("da");
        TestClient b = newUser("db");
        long conv = conversationBetween(a, b);
        long id = sendRest(a, conv, "delete me").get("messageId").asLong();

        assertThat(b.delete("/api/messages/" + id).status()).isEqualTo(403);
        JsonNode tomb = a.ok(a.delete("/api/messages/" + id));
        assertThat(tomb.get("deleted").asBoolean()).isTrue();
        assertThat(tomb.has("content")).isFalse();

        JsonNode history = b.ok(b.get("/api/conversations/" + conv + "/messages"));
        assertThat(history.get("items").get(0).get("deleted").asBoolean()).isTrue();
        assertThat(history.get("items").get(0).has("content")).isFalse();
        Message stored = messages.findById(id).orElseThrow();
        assertThat(stored.getDeletedAt()).isNotNull();
        assertThat(stored.getDeletedById()).isEqualTo(a.userId);
        assertThat(a.put("/api/messages/" + id, Map.of("content", "revive")).status()).isEqualTo(410);
    }

    @Test
    void roomModeratorCanDeleteMemberMessages() {
        TestClient owner = newUser("mo");
        TestClient member = newUser("mm");
        TestClient other = newUser("mx");
        long room = createRoom(owner, "PUBLIC");
        member.ok(member.post("/api/rooms/" + room + "/join", null));
        other.ok(other.post("/api/rooms/" + room + "/join", null));
        long id = member.ok(member.post("/api/rooms/" + room + "/messages",
                Map.of("content", "spam", "clientMessageId", UUID.randomUUID().toString()))).get("messageId").asLong();

        assertThat(other.delete("/api/messages/" + id).status()).isEqualTo(403);
        assertThat(owner.delete("/api/messages/" + id).status()).isEqualTo(200);
        assertThat(messages.findById(id).orElseThrow().getDeletedById()).isEqualTo(owner.userId);
    }

    @Test
    void searchOnlyReturnsAccessibleMessages() {
        TestClient a = newUser("sa");
        TestClient b = newUser("sb");
        TestClient c = newUser("sc");
        String token = "needle" + UUID.randomUUID().toString().substring(0, 6);
        long conv = conversationBetween(a, b);
        sendRest(a, conv, "find the " + token + " here");
        sendRest(a, conv, "nothing relevant");

        JsonNode hits = b.ok(b.get("/api/messages/search?q=" + token));
        assertThat(hits.get("totalElements").asLong()).isEqualTo(1);
        assertThat(hits.get("items").get(0).get("content").asText()).contains(token);
        assertThat(c.ok(c.get("/api/messages/search?q=" + token)).get("totalElements").asLong()).isZero();
        assertThat(c.get("/api/messages/search?q=" + token + "&conversationId=" + conv).status()).isEqualTo(404);
        assertThat(b.get("/api/messages/search?q=x").status()).isEqualTo(400);

        // LIKE wildcards in the query are treated literally.
        assertThat(b.ok(b.get("/api/messages/search?q=%25%25")).get("totalElements").asLong()).isZero();
    }

    @Test
    void replyMustTargetTheSameChat() {
        TestClient a = newUser("rpa");
        TestClient b = newUser("rpb");
        TestClient c = newUser("rpc");
        long conv1 = conversationBetween(a, b);
        long conv2 = conversationBetween(a, c);
        long original = sendRest(a, conv1, "original").get("messageId").asLong();

        JsonNode reply = a.ok(a.post("/api/conversations/" + conv1 + "/messages",
                Map.of("content", "reply", "clientMessageId", UUID.randomUUID().toString(), "replyToId", original)));
        assertThat(reply.get("replyTo").get("messageId").asLong()).isEqualTo(original);
        assertThat(reply.get("replyTo").get("snippet").asText()).isEqualTo("original");

        TestClient.Response cross = a.post("/api/conversations/" + conv2 + "/messages",
                Map.of("content", "reply", "clientMessageId", UUID.randomUUID().toString(), "replyToId", original));
        assertThat(cross.status()).isEqualTo(400);
    }

    @Test
    void reportsReachTheAdminQueue() {
        TestClient a = newUser("rep");
        TestClient b = newUser("rep2");
        long conv = conversationBetween(a, b);
        long id = sendRest(a, conv, "offensive").get("messageId").asLong();

        assertThat(b.post("/api/messages/" + id + "/report", Map.of("reason", "abusive")).status()).isEqualTo(201);
        assertThat(b.post("/api/messages/" + id + "/report", Map.of("reason", "again")).status()).isEqualTo(409);
        assertThat(a.post("/api/messages/" + id + "/report", Map.of("reason", "self")).status()).isEqualTo(400);

        TestClient admin = newUser("mod");
        var u = users.findByUsernameIgnoreCase(admin.username).orElseThrow();
        u.setRole(Role.ADMIN);
        users.save(u);
        TestClient adminSession = new TestClient(port);
        adminSession.login(admin.username, TestClient.PASSWORD);
        JsonNode reports = adminSession.ok(adminSession.get("/api/admin/reports?status=OPEN&size=100"));
        JsonNode mine = null;
        for (JsonNode r : reports.get("items")) if (r.get("messageId").asLong() == id) mine = r;
        assertThat(mine).isNotNull();
        JsonNode resolved = adminSession.ok(adminSession.post("/api/admin/reports/" + mine.get("id").asLong() + "/resolve",
                Map.of("action", "DELETE_MESSAGE")));
        assertThat(resolved.get("status").asText()).isEqualTo("RESOLVED");
        assertThat(messages.findById(id).orElseThrow().isDeleted()).isTrue();
    }

    @Test
    void messageValidation() {
        TestClient a = newUser("va");
        TestClient b = newUser("vb");
        long conv = conversationBetween(a, b);
        assertThat(a.post("/api/conversations/" + conv + "/messages",
                Map.of("content", "   ", "clientMessageId", UUID.randomUUID().toString())).status()).isEqualTo(400);
        assertThat(a.post("/api/conversations/" + conv + "/messages",
                Map.of("content", "x".repeat(4001), "clientMessageId", UUID.randomUUID().toString())).status()).isEqualTo(400);
        assertThat(a.post("/api/conversations/" + conv + "/messages",
                Map.of("content", "ok", "clientMessageId", "bad id with spaces")).status()).isEqualTo(400);
        // XSS payloads are stored verbatim as text; the client renders them with textContent.
        JsonNode xss = sendRest(a, conv, "<script>alert(1)</script>");
        assertThat(xss.get("content").asText()).isEqualTo("<script>alert(1)</script>");
    }
}
