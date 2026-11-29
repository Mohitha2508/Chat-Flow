package com.chatflow.controller;

import com.chatflow.integration.IntegrationTestBase;
import com.chatflow.integration.TestClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the uniform JSON envelope, safe error messages and security headers. */
class ApiContractTest extends IntegrationTestBase {

    @Test
    void successResponsesUseTheEnvelope() {
        TestClient c = newUser("env");
        TestClient.Response r = c.get("/api/auth/me");
        assertThat(r.body().get("success").asBoolean()).isTrue();
        assertThat(r.body().has("data")).isTrue();
        assertThat(r.body().get("timestamp").asText()).isNotBlank();
    }

    @Test
    void errorsUseTheEnvelopeWithoutInternalDetails() {
        TestClient c = newUser("err");
        TestClient.Response notFound = c.get("/api/rooms/987654321");
        assertThat(notFound.status()).isEqualTo(404);
        JsonNode err = notFound.body().get("error");
        assertThat(notFound.body().get("success").asBoolean()).isFalse();
        assertThat(err.get("code").asText()).isEqualTo("NOT_FOUND");
        assertThat(notFound.body().toString()).doesNotContain("Exception").doesNotContain("at com.");

        TestClient.Response badType = c.get("/api/rooms/not-a-number");
        assertThat(badType.status()).isEqualTo(400);
        assertThat(badType.errorCode()).isEqualTo("BAD_REQUEST");

        TestClient.Response validation = c.post("/api/rooms", Map.of("name", ""));
        assertThat(validation.status()).isEqualTo(400);
        assertThat(validation.body().get("error").get("details").has("name")).isTrue();

        TestClient.Response pageTooBig = c.get("/api/users?size=1000");
        assertThat(pageTooBig.status()).isEqualTo(400);
    }

    @Test
    void securityHeadersArePresent() throws Exception {
        var res = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/index.html")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.headers().firstValue("Content-Security-Policy").orElse("")).contains("default-src 'self'").contains("frame-ancestors 'none'");
        assertThat(res.headers().firstValue("X-Frame-Options").orElse("")).isEqualTo("DENY");
        assertThat(res.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(res.body()).contains("Chat Flow");
    }

    @Test
    void sessionCookieIsHttpOnly() throws Exception {
        String name = unique("ck");
        var http = java.net.http.HttpClient.newHttpClient();
        var csrf = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/auth/csrf")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        String xsrf = csrf.headers().allValues("Set-Cookie").stream().filter(s -> s.startsWith("XSRF-TOKEN="))
                .findFirst().orElseThrow().split(";")[0].substring("XSRF-TOKEN=".length());
        var reg = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/auth/register"))
                        .header("Content-Type", "application/json").header("X-XSRF-TOKEN", xsrf).header("Cookie", "XSRF-TOKEN=" + xsrf)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"username\":\"" + name + "\",\"email\":\"" + name
                                + "@x.test\",\"password\":\"Passw0rd!x\",\"confirmPassword\":\"Passw0rd!x\"}")).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(reg.statusCode()).isEqualTo(201);
        String session = reg.headers().allValues("Set-Cookie").stream().filter(s -> s.startsWith("CHATFLOW_SESSION=")).findFirst().orElseThrow();
        assertThat(session).containsIgnoringCase("HttpOnly").containsIgnoringCase("SameSite=Lax");
    }
}
