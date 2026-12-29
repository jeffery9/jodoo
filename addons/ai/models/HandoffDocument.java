package jodoo.addons.ai.models;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bounded validation of a Handoff Page Document (JAH-PAGE-002, JAH-PAGE-003).
 * Validation scans the untrusted HTML5 text without parsing or executing it:
 * it enforces the self-contained document format, the configurable byte and
 * block limits and rejects external subresource references. Security does not
 * rely on this filtering alone; runtime isolation is defined by JAH-RUN-001.
 */
public final class HandoffDocument {
    public static final String HTML_FORMAT = "text/html; charset=utf-8";

    private static final Pattern HTML_OPEN = Pattern.compile("(?i)<html(?=[\\s>])");
    private static final Pattern HTML_CLOSE = Pattern.compile("(?i)</html\\s*>");
    private static final Pattern SCRIPT_BLOCK = Pattern.compile("(?i)<script(?=[\\s>/])");
    private static final Pattern STYLE_BLOCK = Pattern.compile("(?i)<style(?=[\\s>/])");
    private static final Pattern SCRIPT_SRC = Pattern.compile("(?i)<script\\b[^>]*\\bsrc\\s*=");
    private static final Pattern LINK_TAG = Pattern.compile("(?i)<link\\b");
    private static final Pattern BASE_TAG = Pattern.compile("(?i)<base\\b");
    private static final Pattern OBJECT_TAG = Pattern.compile("(?i)<(?:object|embed)\\b");
    private static final Pattern META_REFRESH = Pattern.compile(
            "(?i)<meta\\b[^>]*http-equiv\\s*=\\s*[\"']?\\s*refresh\\b");
    private static final Pattern CSS_IMPORT = Pattern.compile("(?i)@import\\b");
    private static final Pattern CSS_EXTERNAL_URL = Pattern.compile(
            "(?i)url\\(\\s*[\"']?\\s*(?:https?:|//)");
    private static final Pattern SRCSET = Pattern.compile("(?i)\\bsrcset\\s*=");
    private static final Pattern RESOURCE_SRC = Pattern.compile(
            "(?i)<(?:img|iframe|audio|video|source|track|input)\\b[^>]*\\bsrc\\s*=\\s*[\"']?\\s*([^\"'\\s>]*)");

    private HandoffDocument() {}

    /** Validated document metadata stored with one immutable Page Version. */
    public record Info(String format, int bytes, String hash, int scriptBlocks, int styleBlocks) {}

    public static Info validate(String document, String format, HandoffLimits limits) {
        if (limits == null) throw new IllegalArgumentException("handoff limits are required");
        if (document == null || document.isBlank())
            throw new IllegalArgumentException("page document is required");
        String normalizedFormat = normalizeFormat(format);
        if (document.indexOf('\0') >= 0)
            throw new IllegalArgumentException("page document contains a null character");
        byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limits.maxDocumentBytes())
            throw new IllegalArgumentException("page document exceeds maximum size of "
                    + limits.maxDocumentBytes() + " bytes");
        String trimmed = document.startsWith("\uFEFF") ? document.substring(1) : document;
        trimmed = trimmed.stripLeading();
        if (!trimmed.regionMatches(true, 0, "<!doctype html", 0, 14))
            throw new IllegalArgumentException(
                    "page document must be a self-contained HTML5 document starting with <!DOCTYPE html>");
        if (!HTML_OPEN.matcher(trimmed).find() || !HTML_CLOSE.matcher(trimmed).find())
            throw new IllegalArgumentException(
                    "page document must be a complete HTML5 document with an html root element");
        int scripts = count(SCRIPT_BLOCK, document);
        if (scripts > limits.maxScriptBlocks())
            throw new IllegalArgumentException("page document exceeds maximum script blocks of "
                    + limits.maxScriptBlocks());
        int styles = count(STYLE_BLOCK, document);
        if (styles > limits.maxStyleBlocks())
            throw new IllegalArgumentException("page document exceeds maximum style blocks of "
                    + limits.maxStyleBlocks());
        if (SCRIPT_SRC.matcher(document).find())
            throw new IllegalArgumentException("page document must not load external scripts");
        if (LINK_TAG.matcher(document).find())
            throw new IllegalArgumentException("page document must not contain external link elements");
        if (BASE_TAG.matcher(document).find())
            throw new IllegalArgumentException("page document must not contain a base element");
        if (OBJECT_TAG.matcher(document).find())
            throw new IllegalArgumentException("page document must not contain object or embed elements");
        if (META_REFRESH.matcher(document).find())
            throw new IllegalArgumentException("page document must not contain meta refresh");
        if (CSS_IMPORT.matcher(document).find())
            throw new IllegalArgumentException("page document must not import external stylesheets");
        if (CSS_EXTERNAL_URL.matcher(document).find())
            throw new IllegalArgumentException("page document must not load external resources");
        if (SRCSET.matcher(document).find())
            throw new IllegalArgumentException("page document must not contain srcset resources");
        Matcher src = RESOURCE_SRC.matcher(document);
        while (src.find()) {
            String value = src.group(1);
            if (value == null || !value.regionMatches(true, 0, "data:", 0, 5))
                throw new IllegalArgumentException("page document must not load external resources");
        }
        return new Info(normalizedFormat, bytes.length, sha256Hex(bytes), scripts, styles);
    }

    static String normalizeFormat(String format) {
        if (format == null || format.isBlank()) return HTML_FORMAT;
        String normalized = format.trim().toLowerCase(Locale.ROOT);
        if ("text/html; charset=utf-8".equals(normalized) || "text/html".equals(normalized))
            return HTML_FORMAT;
        throw new IllegalArgumentException("unsupported page document format: " + format);
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static int count(Pattern pattern, String text) {
        int count = 0;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) count++;
        return count;
    }
}
