package com.chatflow.service;

import com.chatflow.entity.AttachmentKind;
import com.chatflow.util.FileTypeDetector;
import com.chatflow.util.FixedWindowRateLimiter;
import com.chatflow.util.LatencyRecorder;
import com.chatflow.util.TextUtils;
import com.chatflow.util.TokenBucket;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class UtilitiesTest {

    @Test
    void detectsTypesFromContentNotExtension() throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
        assertThat(FileTypeDetector.detect(png, "jpg", () -> new ByteArrayInputStream(png)).mimeType()).isEqualTo("image/png");
        byte[] pdf = "%PDF-1.4 ...".getBytes();
        assertThat(FileTypeDetector.detect(pdf, "png", () -> new ByteArrayInputStream(pdf)).kind()).isEqualTo(AttachmentKind.PDF);
        byte[] html = "<html>".getBytes();
        assertThat(FileTypeDetector.detect(html, "png", () -> new ByteArrayInputStream(html))).isNull();
        assertThat(FileTypeDetector.detect(html, "txt", () -> new ByteArrayInputStream(html)).mimeType()).startsWith("text/plain");
        byte[] binary = {'a', 0, 'b'};
        assertThat(FileTypeDetector.detect(binary, "txt", () -> new ByteArrayInputStream(binary))).isNull();
    }

    @Test
    void acceptsRealOoxmlDocuments() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bos)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes());
            zip.closeEntry();
        }
        byte[] docx = bos.toByteArray();
        FileTypeDetector.Detected d = FileTypeDetector.detect(docx, "docx", () -> new ByteArrayInputStream(docx));
        assertThat(d).isNotNull();
        assertThat(d.kind()).isEqualTo(AttachmentKind.DOCUMENT);
        // The same container declared as a spreadsheet is rejected (no xl/ part).
        assertThat(FileTypeDetector.detect(docx, "xlsx", () -> new ByteArrayInputStream(docx))).isNull();
    }

    @Test
    void filenamesAreSanitised() {
        assertThat(TextUtils.safeFilename("../../etc/passwd")).isEqualTo("passwd");
        assertThat(TextUtils.safeFilename("C:\\Users\\x\\evil<>.pdf")).isEqualTo("evil__.pdf");
        assertThat(TextUtils.safeFilename("...hidden")).isEqualTo("hidden");
        assertThat(TextUtils.safeFilename(null)).isEqualTo("file");
        assertThat(TextUtils.safeFilename("a".repeat(300) + ".png")).hasSizeLessThanOrEqualTo(150).endsWith(".png");
    }

    @Test
    void likePatternsEscapeWildcards() {
        assertThat(TextUtils.containsPattern("50%_off!")).isEqualTo("%50!%!_off!!%");
        assertThat(TextUtils.prefixPattern("Bob")).isEqualTo("bob%");
    }

    @Test
    void tokenBucketAllowsBurstThenLimits() {
        TokenBucket bucket = new TokenBucket(5, 0.0001);
        int allowed = 0;
        for (int i = 0; i < 20; i++) if (bucket.tryConsume()) allowed++;
        assertThat(allowed).isEqualTo(5);
    }

    @Test
    void fixedWindowLimiterCountsPerKey() {
        FixedWindowRateLimiter limiter = new FixedWindowRateLimiter(3, 60);
        for (int i = 0; i < 3; i++) assertThat(limiter.tryAcquire("ip-1")).isTrue();
        assertThat(limiter.tryAcquire("ip-1")).isFalse();
        assertThat(limiter.tryAcquire("ip-2")).isTrue();
        limiter.reset("ip-1");
        assertThat(limiter.tryAcquire("ip-1")).isTrue();
    }

    @Test
    void latencyRecorderComputesPercentiles() {
        LatencyRecorder r = new LatencyRecorder(1000);
        for (int i = 1; i <= 100; i++) r.recordNanos(i * 1_000_000L);
        var s = r.snapshot();
        assertThat(s.get("samples")).isEqualTo(100L);
        assertThat((double) s.get("p50Ms")).isEqualTo(50.0);
        assertThat((double) s.get("p95Ms")).isEqualTo(95.0);
        assertThat((double) s.get("maxMs")).isEqualTo(100.0);
    }
}
