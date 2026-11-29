package com.chatflow.integration;

import com.chatflow.entity.Role;
import com.chatflow.entity.User;
import com.chatflow.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AuthIntegrationTest extends IntegrationTestBase {

    @Autowired
    UserRepository users;

    @Test
    void registrationCreatesAccountWithBcryptHashAndSignsIn() {
        TestClient c = newUser("reg");
        TestClient.Response me = c.get("/api/auth/me");
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.data().get("username").asText()).isEqualTo(c.username);
        assertThat(me.data().has("passwordHash")).isFalse();

        User stored = users.findByUsernameIgnoreCase(c.username).orElseThrow();
        assertThat(stored.getPasswordHash()).startsWith("$2").isNotEqualTo(TestClient.PASSWORD);
    }

    @Test
    void registrationValidatesInput() {
        TestClient c = new TestClient(port);
        String name = unique("bad");
        TestClient.Response mismatch = c.post("/api/auth/register", Map.of("username", name, "email", name + "@x.test",
                "password", "Passw0rd!x", "confirmPassword", "Different1"));
        assertThat(mismatch.status()).isEqualTo(400);
        assertThat(mismatch.errorCode()).isEqualTo("PASSWORD_MISMATCH");

        TestClient.Response weak = c.post("/api/auth/register", Map.of("username", name, "email", name + "@x.test",
                "password", "short", "confirmPassword", "short"));
        assertThat(weak.status()).isEqualTo(400);
        assertThat(weak.errorCode()).isEqualTo("VALIDATION_FAILED");
        assertThat(weak.body().get("error").get("details").has("password")).isTrue();

        TestClient.Response badName = c.post("/api/auth/register", Map.of("username", "no spaces!", "email", name + "@x.test",
                "password", "Passw0rd!x", "confirmPassword", "Passw0rd!x"));
        assertThat(badName.status()).isEqualTo(400);
    }

    @Test
    void duplicateUsernameAndEmailAreRejected() {
        TestClient existing = newUser("dup");
        TestClient c = new TestClient(port);
        TestClient.Response r = c.post("/api/auth/register", Map.of("username", existing.username.toUpperCase(),
                "email", "other_" + existing.username + "@x.test", "password", "Passw0rd!x", "confirmPassword", "Passw0rd!x"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.errorCode()).isEqualTo("USERNAME_TAKEN");

        TestClient.Response r2 = c.post("/api/auth/register", Map.of("username", unique("x"),
                "email", existing.username + "@example.test", "password", "Passw0rd!x", "confirmPassword", "Passw0rd!x"));
        assertThat(r2.status()).isEqualTo(409);
        assertThat(r2.errorCode()).isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void loginWithUsernameOrEmailAndRejectsBadPassword() {
        TestClient registered = newUser("login");
        TestClient c = new TestClient(port);
        TestClient.Response bad = c.login(registered.username, "WrongPass1");
        assertThat(bad.status()).isEqualTo(401);
        assertThat(bad.errorCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(c.get("/api/auth/me").status()).isEqualTo(401);

        assertThat(c.login(registered.username + "@example.test", TestClient.PASSWORD).status()).isEqualTo(200);
        assertThat(c.get("/api/auth/me").status()).isEqualTo(200);
    }

    @Test
    void sessionIdIsRotatedOnLogin() {
        TestClient registered = newUser("fix");
        // Registration already established a session; authenticating again must issue a new session id.
        String before = registered.cookie("CHATFLOW_SESSION");
        assertThat(before).isNotNull();
        assertThat(registered.login(registered.username, TestClient.PASSWORD).status()).isEqualTo(200);
        String after = registered.cookie("CHATFLOW_SESSION");
        assertThat(after).isNotNull().isNotEqualTo(before);
        assertThat(registered.get("/api/auth/me").status()).isEqualTo(200);
    }

    @Test
    void stateChangingRequestsRequireCsrfToken() {
        TestClient c = newUser("csrf");
        TestClient.Response r = c.postWithoutCsrf("/api/rooms", Map.of("name", unique("room"), "visibility", "PUBLIC"));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.errorCode()).isEqualTo("CSRF_INVALID");
    }

    @Test
    void logoutInvalidatesTheSession() {
        TestClient c = newUser("logout");
        assertThat(c.post("/api/auth/logout", null).status()).isEqualTo(200);
        assertThat(c.get("/api/auth/me").status()).isEqualTo(401);
        assertThat(c.get("/api/conversations").status()).isEqualTo(401);
    }

    @Test
    void protectedEndpointsRequireAuthentication() {
        TestClient anon = new TestClient(port);
        for (String path : new String[]{"/api/conversations", "/api/rooms", "/api/users/search?q=a", "/api/admin/dashboard"}) {
            TestClient.Response r = anon.get(path);
            assertThat(r.status()).as(path).isEqualTo(401);
            assertThat(r.errorCode()).isEqualTo("UNAUTHENTICATED");
        }
    }

    @Test
    void adminEndpointsRequireAdminRole() {
        TestClient user = newUser("plain");
        assertThat(user.get("/api/admin/dashboard").status()).isEqualTo(403);
        assertThat(user.get("/api/admin/statistics").status()).isEqualTo(403);

        TestClient admin = newUser("admin");
        User u = users.findByUsernameIgnoreCase(admin.username).orElseThrow();
        u.setRole(Role.ADMIN);
        users.save(u);
        TestClient fresh = new TestClient(port);
        fresh.login(admin.username, TestClient.PASSWORD);
        TestClient.Response dash = fresh.get("/api/admin/dashboard");
        assertThat(dash.status()).isEqualTo(200);
        assertThat(dash.data().get("totalUsers").asLong()).isGreaterThanOrEqualTo(2);
        TestClient.Response stats = fresh.get("/api/admin/statistics");
        assertThat(stats.status()).isEqualTo(200);
        assertThat(stats.data().get("messagesPerDay").size()).isEqualTo(7);
        assertThat(stats.data().get("database").get("probeQueryMs").asDouble()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void disabledUserCannotLogIn() {
        TestClient c = newUser("disabled");
        User u = users.findByUsernameIgnoreCase(c.username).orElseThrow();
        u.setEnabled(false);
        users.save(u);
        TestClient.Response r = new TestClient(port).login(c.username, TestClient.PASSWORD);
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.errorCode()).isEqualTo("ACCOUNT_DISABLED");
    }
}
