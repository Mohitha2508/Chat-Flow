package com.chatflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoomApiIntegrationTest extends IntegrationTestBase {

    @Test
    void creatorBecomesOwnerAndNamesAreUnique() {
        TestClient owner = newUser("own");
        String name = unique("Team");
        JsonNode room = owner.ok(owner.post("/api/rooms", Map.of("name", name, "visibility", "PUBLIC")));
        assertThat(room.get("myRole").asText()).isEqualTo("OWNER");
        assertThat(room.get("memberCount").asLong()).isEqualTo(1);
        assertThat(owner.post("/api/rooms", Map.of("name", name.toLowerCase(), "visibility", "PUBLIC")).status()).isEqualTo(409);
        assertThat(owner.post("/api/rooms", Map.of("name", "x", "visibility", "PUBLIC")).status()).isEqualTo(400);
    }

    @Test
    void privateRoomsAreInvisibleAndNotJoinable() {
        TestClient owner = newUser("po");
        TestClient stranger = newUser("ps");
        long room = createRoom(owner, "PRIVATE");

        JsonNode discover = stranger.ok(stranger.get("/api/rooms?size=100"));
        for (JsonNode r : discover.get("items")) assertThat(r.get("id").asLong()).isNotEqualTo(room);
        assertThat(stranger.get("/api/rooms/" + room).status()).isEqualTo(404);
        assertThat(stranger.post("/api/rooms/" + room + "/join", null).status()).isEqualTo(404);
        assertThat(stranger.get("/api/rooms/" + room + "/members").status()).isEqualTo(404);

        // Owner invites the stranger, who can now read it.
        owner.ok(owner.post("/api/rooms/" + room + "/members", Map.of("userId", stranger.userId)));
        assertThat(stranger.get("/api/rooms/" + room + "/messages").status()).isEqualTo(200);
    }

    @Test
    void joinLeaveAndMemberList() {
        TestClient owner = newUser("jo");
        TestClient user = newUser("ju");
        long room = createRoom(owner, "PUBLIC");

        JsonNode joined = user.ok(user.post("/api/rooms/" + room + "/join", null));
        assertThat(joined.get("joined").asBoolean()).isTrue();
        assertThat(joined.get("myRole").asText()).isEqualTo("MEMBER");
        user.ok(user.post("/api/rooms/" + room + "/join", null)); // idempotent

        JsonNode members = owner.ok(owner.get("/api/rooms/" + room + "/members"));
        assertThat(members.size()).isEqualTo(2);
        assertThat(members.get(0).get("role").asText()).isEqualTo("OWNER");

        user.ok(user.post("/api/rooms/" + room + "/leave", null));
        assertThat(owner.ok(owner.get("/api/rooms/" + room + "/members")).size()).isEqualTo(1);
        assertThat(user.get("/api/rooms/" + room + "/messages").status()).isEqualTo(403);

        TestClient.Response ownerLeave = owner.post("/api/rooms/" + room + "/leave", null);
        assertThat(ownerLeave.status()).isEqualTo(409);
        assertThat(ownerLeave.errorCode()).isEqualTo("OWNER_CANNOT_LEAVE");
    }

    @Test
    void roleHierarchyIsEnforcedForMemberManagement() {
        TestClient owner = newUser("ho");
        TestClient admin = newUser("ha");
        TestClient m1 = newUser("h1");
        TestClient m2 = newUser("h2");
        long room = createRoom(owner, "PUBLIC");
        for (TestClient u : new TestClient[]{admin, m1, m2}) u.ok(u.post("/api/rooms/" + room + "/join", null));

        // Members cannot manage; only the owner changes roles.
        assertThat(m1.delete("/api/rooms/" + room + "/members/" + m2.userId).status()).isEqualTo(403);
        assertThat(admin.put("/api/rooms/" + room + "/members/" + m1.userId + "/role", Map.of("role", "ADMIN")).status()).isEqualTo(403);
        owner.ok(owner.put("/api/rooms/" + room + "/members/" + admin.userId + "/role", Map.of("role", "ADMIN")));

        // Admin removes a member but not the owner.
        assertThat(admin.delete("/api/rooms/" + room + "/members/" + m1.userId).status()).isEqualTo(200);
        assertThat(admin.delete("/api/rooms/" + room + "/members/" + owner.userId).status()).isEqualTo(403);
        // Owner transfers ownership; previous owner becomes admin.
        owner.ok(owner.put("/api/rooms/" + room + "/members/" + admin.userId + "/role", Map.of("role", "OWNER")));
        assertThat(owner.ok(owner.get("/api/rooms/" + room)).get("myRole").asText()).isEqualTo("ADMIN");
        assertThat(admin.ok(admin.get("/api/rooms/" + room)).get("myRole").asText()).isEqualTo("OWNER");
    }

    @Test
    void onlyOwnerDeletesRoomAndDeletedRoomIsClosed() {
        TestClient owner = newUser("do");
        TestClient member = newUser("dm");
        long room = createRoom(owner, "PUBLIC");
        member.ok(member.post("/api/rooms/" + room + "/join", null));

        assertThat(member.delete("/api/rooms/" + room).status()).isEqualTo(403);
        assertThat(owner.delete("/api/rooms/" + room).status()).isEqualTo(200);
        assertThat(owner.get("/api/rooms/" + room).status()).isEqualTo(404);
        assertThat(member.get("/api/rooms/" + room + "/messages").status()).isEqualTo(404);
        assertThat(owner.ok(owner.get("/api/rooms?scope=mine")).toString()).doesNotContain("\"id\":" + room + ",");
    }

    @Test
    void discoverySearchesByName() {
        TestClient owner = newUser("so");
        String name = unique("Astronomy");
        owner.ok(owner.post("/api/rooms", Map.of("name", name, "description", "stars", "visibility", "PUBLIC")));
        TestClient other = newUser("sx");
        JsonNode result = other.ok(other.get("/api/rooms?q=" + name.substring(0, 14)));
        assertThat(result.get("items").size()).isGreaterThanOrEqualTo(1);
        assertThat(result.get("items").get(0).get("joined").asBoolean()).isFalse();
    }
}
