package com.chatflow.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;

public final class TextUtils {
    private TextUtils() { }

    /** Escape character used in every LIKE query ({@code escape '!'}); portable across MySQL and H2. */
    public static final char LIKE_ESCAPE = '!';

    public static String escapeLike(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (char c : raw.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c == '%' || c == '_' || c == LIKE_ESCAPE) sb.append(LIKE_ESCAPE);
            sb.append(c);
        }
        return sb.toString();
    }

    public static String containsPattern(String raw) {
        return "%" + escapeLike(raw) + "%";
    }

    public static String prefixPattern(String raw) {
        return escapeLike(raw) + "%";
    }

    /** Returns null for null/blank input, otherwise the trimmed value. */
    public static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }

    /** Strips control characters (except newline/tab) that have no place in chat text. */
    public static String sanitizeMessage(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder(s.length());
        s.codePoints().forEach(cp -> {
            if (cp == '\n' || cp == '\t' || !Character.isISOControl(cp)) sb.appendCodePoint(cp);
        });
        return sb.toString().strip();
    }

    public static String snippet(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Produces a display-safe file name: no path components, no control or reserved characters,
     * bounded length. It is only ever shown to users; files on disk use random names.
     */
    public static String safeFilename(String original) {
        if (original == null || original.isBlank()) return "file";
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = Normalizer.normalize(name, Normalizer.Form.NFC);
        name = name.replaceAll("[\\p{Cntrl}<>:\"|?*]", "_").replaceAll("^\\.+", "").strip();
        if (name.isEmpty()) name = "file";
        if (name.length() > 150) {
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 && name.length() - dot <= 10 ? name.substring(dot) : "";
            name = name.substring(0, 150 - ext.length()) + ext;
        }
        return name;
    }

    public static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
