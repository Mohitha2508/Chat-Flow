package com.chatflow.controller;

import com.chatflow.entity.Attachment;
import com.chatflow.util.FileTypeDetector;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;

/** Safe file responses: real MIME type, explicit disposition, no sniffing, sandboxed CSP. */
final class FileResponses {
    private FileResponses() { }

    static ResponseEntity<Resource> serve(Attachment a, Resource body, boolean inlineRequested) {
        // Only raster images may render inline; everything else is always a download.
        boolean inline = inlineRequested && FileTypeDetector.IMAGE_MIME.contains(a.getMimeType());
        ContentDisposition cd = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(a.getOriginalFilename(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(a.getMimeType()))
                .contentLength(a.getSizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; img-src 'self'; sandbox")
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .body(body);
    }
}
