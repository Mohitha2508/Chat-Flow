package com.chatflow.util;

import com.chatflow.entity.AttachmentKind;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Detects the real type of an upload from its content (magic bytes). The extension is only used to pick
 * between formats that share a container (e.g. DOCX vs XLSX, both ZIP) and must agree with the content.
 * Anything not on the allow-list (executables, HTML, SVG, scripts...) is rejected.
 */
public final class FileTypeDetector {
    private FileTypeDetector() { }

    public record Detected(String mimeType, AttachmentKind kind, String extension) { }

    private static final Map<String, String> OOXML = Map.of(
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    private static final Map<String, String> OOXML_DIR = Map.of("docx", "word/", "xlsx", "xl/", "pptx", "ppt/");
    private static final Map<String, String> OLE = Map.of(
            "doc", "application/msword", "xls", "application/vnd.ms-excel", "ppt", "application/vnd.ms-powerpoint");
    private static final Map<String, String> TEXT = Map.of(
            "txt", "text/plain", "csv", "text/csv", "md", "text/markdown", "log", "text/plain");
    public static final Set<String> IMAGE_MIME = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");

    /**
     * @param head      first bytes of the file (at least 16, ideally 8 KB)
     * @param extension lower-case extension from the client-supplied name ("" if none)
     * @param full      opens the whole file again (needed to inspect ZIP containers)
     */
    public static Detected detect(byte[] head, String extension, StreamSupplier full) throws IOException {
        if (startsWith(head, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) return new Detected("image/png", AttachmentKind.IMAGE, "png");
        if (startsWith(head, 0xFF, 0xD8, 0xFF)) return new Detected("image/jpeg", AttachmentKind.IMAGE, "jpg");
        if (startsWith(head, 'G', 'I', 'F', '8') && head.length > 5 && (head[4] == '7' || head[4] == '9') && head[5] == 'a') {
            return new Detected("image/gif", AttachmentKind.IMAGE, "gif");
        }
        if (startsWith(head, 'R', 'I', 'F', 'F') && head.length >= 12
                && head[8] == 'W' && head[9] == 'E' && head[10] == 'B' && head[11] == 'P') {
            return new Detected("image/webp", AttachmentKind.IMAGE, "webp");
        }
        if (startsWith(head, '%', 'P', 'D', 'F', '-')) return new Detected("application/pdf", AttachmentKind.PDF, "pdf");
        if (startsWith(head, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) && OLE.containsKey(extension)) {
            return new Detected(OLE.get(extension), AttachmentKind.DOCUMENT, extension);
        }
        if (startsWith(head, 'P', 'K', 0x03, 0x04)) {
            if (OOXML.containsKey(extension) && isOoxml(full, OOXML_DIR.get(extension))) {
                return new Detected(OOXML.get(extension), AttachmentKind.DOCUMENT, extension);
            }
            if ("zip".equals(extension)) return new Detected("application/zip", AttachmentKind.DOCUMENT, "zip");
            return null;
        }
        if (TEXT.containsKey(extension) && isPlainUtf8(head)) {
            return new Detected(TEXT.get(extension) + "; charset=utf-8", AttachmentKind.DOCUMENT, extension);
        }
        return null;
    }

    @FunctionalInterface
    public interface StreamSupplier {
        InputStream open() throws IOException;
    }

    private static boolean isOoxml(StreamSupplier full, String partPrefix) throws IOException {
        boolean contentTypes = false;
        boolean part = false;
        try (ZipInputStream zip = new ZipInputStream(full.open())) {
            ZipEntry e;
            int scanned = 0;
            while ((e = zip.getNextEntry()) != null && scanned++ < 500) {
                String n = e.getName();
                if (n.equals("[Content_Types].xml")) contentTypes = true;
                if (n.startsWith(partPrefix)) part = true;
                if (contentTypes && part) return true;
            }
        } catch (IOException | IllegalArgumentException malformed) {
            return false;
        }
        return false;
    }

    private static boolean isPlainUtf8(byte[] head) {
        for (byte b : head) if (b == 0) return false;
        try {
            // Trailing bytes may cut a multi-byte sequence, so only "malformed" (not "underflow") is fatal.
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(head, 0, Math.max(0, head.length - 4)));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static boolean startsWith(byte[] data, int... sig) {
        if (data.length < sig.length) return false;
        for (int i = 0; i < sig.length; i++) if ((data[i] & 0xFF) != sig[i]) return false;
        return true;
    }
}
