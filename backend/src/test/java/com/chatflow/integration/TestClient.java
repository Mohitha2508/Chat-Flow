package com.chatflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * A browser-like HTTP client for integration tests: keeps cookies (session + XSRF-TOKEN) in a simple jar,
 * sends the CSRF header on unsafe requests, and opens authenticated WebSocket connections.
 */
public final class TestClient {

    public static final String ORIGIN = "http://chatflow.test";
    public static final String PASSWORD = "Passw0rd!x";
    private static final ObjectMapper OM = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public record Response(int status, JsonNode body) {
        public JsonNode data() { return body == null ? null : body.get("data"); }
        public String errorCode() { return body == null || body.get("error") == null ? null : body.get("error").get("code").asText(); }
    }

    private final String base;
    private final int port;
    private final Map<String, String> jar = new ConcurrentHashMap<>();
    public long userId;
    public String username;

    public TestClient(int port) {
        this.port = port;
        this.base = "http://localhost:" + port;
    }

    public static TestClient registered(int port, String username) {
        TestClient c = new TestClient(port);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("email", username + "@example.test");
        body.put("password", PASSWORD);
        body.put("confirmPassword", PASSWORD);
        body.put("displayName", "User " + username);
        Response r = c.post("/api/auth/register", body);
        if (r.status() != 201) throw new IllegalStateException("register failed: " + r.status() + " " + r.body());
        c.userId = r.data().get("id").asLong();
        c.username = username;
        return c;
    }

    public Response login(String identifier, String password) {
        Response r = post("/api/auth/login", Map.of("identifier", identifier, "password", password));
        if (r.status() == 200) {
            userId = r.data().get("id").asLong();
            username = r.data().get("username").asText();
        }
        return r;
    }

    public Response get(String path) { return send("GET", path, null, true); }
    public Response post(String path, Object body) { return send("POST", path, body, true); }
    public Response put(String path, Object body) { return send("PUT", path, body, true); }
    public Response delete(String path) { return send("DELETE", path, null, true); }
    public Response postWithoutCsrf(String path, Object body) { return send("POST", path, body, false); }

    public JsonNode ok(Response r) {
        if (r.status() / 100 != 2) throw new AssertionError("Expected 2xx but got " + r.status() + ": " + r.body());
        return r.data();
    }

    private Response send(String method, String path, Object body, boolean withCsrf) {
        try {
            if (!method.equals("GET") && withCsrf && !jar.containsKey("XSRF-TOKEN")) fetchCsrf();
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json");
            if (!method.equals("GET") && withCsrf) b.header("X-XSRF-TOKEN", jar.get("XSRF-TOKEN"));
            if (!jar.isEmpty()) b.header("Cookie", cookieHeader());
            if (body != null) {
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(OM.writeValueAsString(body)));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> res = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            absorbCookies(res);
            JsonNode json = res.body() == null || res.body().isBlank() ? null : OM.readTree(res.body());
            return new Response(res.statusCode(), json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void fetchCsrf() throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/auth/csrf")).GET();
        if (!jar.isEmpty()) b.header("Cookie", cookieHeader());
        absorbCookies(HTTP.send(b.build(), HttpResponse.BodyHandlers.discarding()));
    }

    /** Multipart upload of a single "file" part, as a browser form would send it. */
    public Response upload(String path, String filename, String contentType, byte[] bytes) {
        try {
            if (!jar.containsKey("XSRF-TOKEN")) fetchCsrf();
            String boundary = "----chatflow" + System.nanoTime();
            var out = new java.io.ByteArrayOutputStream();
            out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename
                    + "\"\r\nContent-Type: " + contentType + "\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.write(bytes);
            out.write(("\r\n--" + boundary + "--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .header("X-XSRF-TOKEN", jar.get("XSRF-TOKEN"))
                    .header("Cookie", cookieHeader())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            absorbCookies(res);
            JsonNode json = res.body() == null || res.body().isBlank() ? null : OM.readTree(res.body());
            return new Response(res.statusCode(), json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Raw GET, for checking file responses and their headers. */
    public HttpResponse<byte[]> raw(String path) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).GET();
            if (!jar.isEmpty()) b.header("Cookie", cookieHeader());
            return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void absorbCookies(HttpResponse<?> res) {
        for (String header : res.headers().allValues("Set-Cookie")) {
            String[] parts = header.split(";");
            int eq = parts[0].indexOf('=');
            String name = parts[0].substring(0, eq).trim();
            String value = parts[0].substring(eq + 1).trim();
            boolean expired = value.isEmpty();
            for (int i = 1; i < parts.length; i++) {
                String attr = parts[i].trim().toLowerCase(Locale.ROOT);
                if (attr.equals("max-age=0") || attr.startsWith("expires=thu, 01 jan 1970")) expired = true;
            }
            if (expired) jar.remove(name); else jar.put(name, value);
        }
    }

    public String cookie(String name) {
        return jar.get(name);
    }

    public String cookieHeader() {
        return jar.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("; "));
    }

    public WsClient ws() {
        return WsClient.connect(port, cookieHeader(), ORIGIN);
    }

    public WsClient ws(String origin) {
        return WsClient.connect(port, cookieHeader(), origin);
    }
}
