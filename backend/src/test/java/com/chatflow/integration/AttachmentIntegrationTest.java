package com.chatflow.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Uploads go through real multipart HTTP requests (session cookie + CSRF header), like the browser. */
class AttachmentIntegrationTest extends IntegrationTestBase {

    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R', 0, 0, 0, 1};
    static final byte[] PDF = "%PDF-1.7\n1 0 obj << >> endobj\ntrailer << >>\n%%EOF".getBytes();

    private static long id(TestClient.Response r) {
        return r.data().get("id").asLong();
    }

    @Test
    void validImageIsStoredAndServedSafely() {
        TestClient a = newUser("img");
        TestClient.Response r = a.upload("/api/attachments/upload", "../../etc/holiday photo.png", "image/png", PNG);
        assertThat(r.status()).isEqualTo(201);
        JsonNode data = r.data();
        assertThat(data.get("kind").asText()).isEqualTo("IMAGE");
        assertThat(data.get("mimeType").asText()).isEqualTo("image/png");
        assertThat(data.get("filename").asText()).isEqualTo("holiday photo.png"); // path components stripped

        HttpResponse<byte[]> file = a.raw("/api/attachments/" + id(r) + "/download?inline=true");
        assertThat(file.statusCode()).isEqualTo(200);
        assertThat(file.headers().firstValue("Content-Type").orElse("")).isEqualTo("image/png");
        assertThat(file.headers().firstValue("X-Content-Type-Options").orElse("")).isEqualTo("nosniff");
        assertThat(file.headers().firstValue("Content-Disposition").orElse("")).startsWith("inline");
        assertThat(file.body()).isEqualTo(PNG);
    }

    @Test
    void pdfIsAlwaysServedAsDownload() {
        TestClient a = newUser("pdf");
        TestClient.Response r = a.upload("/api/attachments/upload", "report.pdf", "application/pdf", PDF);
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.data().get("kind").asText()).isEqualTo("PDF");
        HttpResponse<byte[]> file = a.raw("/api/attachments/" + id(r) + "/download?inline=true");
        assertThat(file.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment");
    }

    @Test
    void contentThatDoesNotMatchAnAllowedTypeIsRejected() {
        TestClient a = newUser("fake");
        // HTML disguised as a PNG: the extension and declared type lie, the bytes do not.
        assertThat(a.upload("/api/attachments/upload", "cat.png", "image/png",
                "<html><script>alert(1)</script></html>".getBytes()).status()).isEqualTo(415);
        assertThat(a.upload("/api/attachments/upload", "page.html", "text/html", "<html></html>".getBytes()).status()).isEqualTo(415);
        assertThat(a.upload("/api/attachments/upload", "icon.svg", "image/svg+xml",
                "<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes()).status()).isEqualTo(415);
        assertThat(a.upload("/api/attachments/upload", "tool.exe", "application/octet-stream",
                new byte[]{'M', 'Z', 0, 0}).status()).isEqualTo(415);
        // A ZIP renamed to .docx without the OOXML structure is rejected.
        assertThat(a.upload("/api/attachments/upload", "doc.docx", "application/octet-stream",
                new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0}).status()).isEqualTo(415);
    }

    @Test
    void emptyAndOversizedFilesAreRejected() {
        TestClient a = newUser("size");
        assertThat(a.upload("/api/attachments/upload", "empty.png", "image/png", new byte[0]).status()).isEqualTo(400);
        byte[] big = new byte[10 * 1024 * 1024 + 10];
        System.arraycopy(PNG, 0, big, 0, PNG.length);
        assertThat(a.upload("/api/attachments/upload", "huge.png", "image/png", big).status()).isEqualTo(413);
    }

    @Test
    void downloadRequiresAccessToAMessageCarryingTheFile() {
        TestClient a = newUser("da");
        TestClient b = newUser("db");
        TestClient c = newUser("dc");
        long fileId = id(a.upload("/api/attachments/upload", "plan.pdf", "application/pdf", PDF));
        assertThat(b.raw("/api/attachments/" + fileId + "/download").statusCode()).isEqualTo(404);

        long conv = conversationBetween(a, b);
        JsonNode msg = a.ok(a.post("/api/conversations/" + conv + "/messages",
                Map.of("clientMessageId", UUID.randomUUID().toString(), "attachmentId", fileId)));
        assertThat(msg.get("attachment").get("id").asLong()).isEqualTo(fileId);

        assertThat(b.raw("/api/attachments/" + fileId + "/download").statusCode()).isEqualTo(200);
        assertThat(c.raw("/api/attachments/" + fileId + "/download").statusCode()).isEqualTo(404);
        assertThat(b.ok(b.get("/api/conversations/" + conv + "/media")).size()).isEqualTo(1);

        // Nobody can attach a file they did not upload.
        long conv2 = conversationBetween(b, c);
        assertThat(b.post("/api/conversations/" + conv2 + "/messages",
                Map.of("clientMessageId", UUID.randomUUID().toString(), "attachmentId", fileId)).status()).isEqualTo(403);
    }

    @Test
    void avatarUploadAcceptsImagesOnly() {
        TestClient a = newUser("av");
        assertThat(a.upload("/api/users/me/avatar", "me.png", "image/png", PNG).status()).isEqualTo(200);
        JsonNode me = a.ok(a.get("/api/auth/me"));
        assertThat(me.get("avatarUrl").asText()).startsWith("/api/users/" + a.userId + "/avatar");
        assertThat(a.upload("/api/users/me/avatar", "cv.pdf", "application/pdf", PDF).status()).isEqualTo(400);
        TestClient other = newUser("avx");
        assertThat(other.raw("/api/users/" + a.userId + "/avatar").statusCode()).isEqualTo(200);
    }
}
