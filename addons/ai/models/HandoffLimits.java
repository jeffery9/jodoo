package jodoo.addons.ai.models;

import java.time.Duration;

/**
 * Configurable bounds and retention windows for Agent Handoff Pages
 * (JAH-PAGE-003, JAH-AUDIT-001). Defaults are the safe maximums from the
 * specification; each value can be overridden through a system property under
 * {@link #PROPERTY_PREFIX}. The audit retention can never be configured below
 * the mandatory 365 days.
 */
public record HandoffLimits(int maxDocumentBytes, int maxScriptBlocks, int maxStyleBlocks,
                            int maxActivePagesPerCreator, int maxActivePagesPerOperator,
                            int contentRetentionDays, int auditRetentionDays,
                            int maxRequestsPerWindow, int rateLimitWindowSeconds) {
    public static final int DEFAULT_MAX_DOCUMENT_BYTES = 512 * 1024;
    public static final int DEFAULT_MAX_SCRIPT_BLOCKS = 64;
    public static final int DEFAULT_MAX_STYLE_BLOCKS = 64;
    public static final int DEFAULT_MAX_ACTIVE_PAGES_PER_CREATOR = 100;
    public static final int DEFAULT_MAX_ACTIVE_PAGES_PER_OPERATOR = 100;
    public static final int DEFAULT_CONTENT_RETENTION_DAYS = 90;
    public static final int DEFAULT_AUDIT_RETENTION_DAYS = 365;
    public static final int DEFAULT_MAX_REQUESTS_PER_WINDOW = 120;
    public static final int DEFAULT_RATE_LIMIT_WINDOW_SECONDS = 60;
    public static final String PROPERTY_PREFIX = "jodoo.ai.handoff.";

    public HandoffLimits {
        requirePositive("maxDocumentBytes", maxDocumentBytes);
        requirePositive("maxScriptBlocks", maxScriptBlocks);
        requirePositive("maxStyleBlocks", maxStyleBlocks);
        requirePositive("maxActivePagesPerCreator", maxActivePagesPerCreator);
        requirePositive("maxActivePagesPerOperator", maxActivePagesPerOperator);
        requirePositive("contentRetentionDays", contentRetentionDays);
        if (auditRetentionDays < DEFAULT_AUDIT_RETENTION_DAYS)
            throw new IllegalArgumentException(
                    "audit retention must be at least " + DEFAULT_AUDIT_RETENTION_DAYS + " days");
        requirePositive("maxRequestsPerWindow", maxRequestsPerWindow);
        requirePositive("rateLimitWindowSeconds", rateLimitWindowSeconds);
    }

    /** Seven-field constructor kept for callers that predate rate-limit bounds. */
    public HandoffLimits(int maxDocumentBytes, int maxScriptBlocks, int maxStyleBlocks,
                         int maxActivePagesPerCreator, int maxActivePagesPerOperator,
                         int contentRetentionDays, int auditRetentionDays) {
        this(maxDocumentBytes, maxScriptBlocks, maxStyleBlocks, maxActivePagesPerCreator,
                maxActivePagesPerOperator, contentRetentionDays, auditRetentionDays,
                DEFAULT_MAX_REQUESTS_PER_WINDOW, DEFAULT_RATE_LIMIT_WINDOW_SECONDS);
    }

    public static HandoffLimits defaults() {
        return new HandoffLimits(
                intProperty("max_document_bytes", DEFAULT_MAX_DOCUMENT_BYTES),
                intProperty("max_script_blocks", DEFAULT_MAX_SCRIPT_BLOCKS),
                intProperty("max_style_blocks", DEFAULT_MAX_STYLE_BLOCKS),
                intProperty("max_active_pages_per_creator", DEFAULT_MAX_ACTIVE_PAGES_PER_CREATOR),
                intProperty("max_active_pages_per_operator", DEFAULT_MAX_ACTIVE_PAGES_PER_OPERATOR),
                intProperty("content_retention_days", DEFAULT_CONTENT_RETENTION_DAYS),
                intProperty("audit_retention_days", DEFAULT_AUDIT_RETENTION_DAYS),
                intProperty("max_requests_per_window", DEFAULT_MAX_REQUESTS_PER_WINDOW),
                intProperty("rate_limit_window_seconds", DEFAULT_RATE_LIMIT_WINDOW_SECONDS));
    }

    public HandoffLimits withMaxDocumentBytes(int value) {
        return new HandoffLimits(value, maxScriptBlocks, maxStyleBlocks,
                maxActivePagesPerCreator, maxActivePagesPerOperator,
                contentRetentionDays, auditRetentionDays,
                maxRequestsPerWindow, rateLimitWindowSeconds);
    }

    public HandoffLimits withMaxScriptBlocks(int value) {
        return new HandoffLimits(maxDocumentBytes, value, maxStyleBlocks,
                maxActivePagesPerCreator, maxActivePagesPerOperator,
                contentRetentionDays, auditRetentionDays,
                maxRequestsPerWindow, rateLimitWindowSeconds);
    }

    public HandoffLimits withMaxStyleBlocks(int value) {
        return new HandoffLimits(maxDocumentBytes, maxScriptBlocks, value,
                maxActivePagesPerCreator, maxActivePagesPerOperator,
                contentRetentionDays, auditRetentionDays,
                maxRequestsPerWindow, rateLimitWindowSeconds);
    }

    public HandoffLimits withActivePageLimits(int perCreator, int perOperator) {
        return new HandoffLimits(maxDocumentBytes, maxScriptBlocks, maxStyleBlocks,
                perCreator, perOperator, contentRetentionDays, auditRetentionDays,
                maxRequestsPerWindow, rateLimitWindowSeconds);
    }

    public HandoffLimits withRetentionDays(int contentDays, int auditDays) {
        return new HandoffLimits(maxDocumentBytes, maxScriptBlocks, maxStyleBlocks,
                maxActivePagesPerCreator, maxActivePagesPerOperator, contentDays, auditDays,
                maxRequestsPerWindow, rateLimitWindowSeconds);
    }

    public HandoffLimits withRateLimit(int requestsPerWindow, int windowSeconds) {
        return new HandoffLimits(maxDocumentBytes, maxScriptBlocks, maxStyleBlocks,
                maxActivePagesPerCreator, maxActivePagesPerOperator, contentRetentionDays,
                auditRetentionDays, requestsPerWindow, windowSeconds);
    }

    public Duration contentRetention() { return Duration.ofDays(contentRetentionDays); }

    public Duration auditRetention() { return Duration.ofDays(auditRetentionDays); }

    private static void requirePositive(String name, int value) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive");
    }

    private static int intProperty(String key, int fallback) {
        String raw = System.getProperty(PROPERTY_PREFIX + key);
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int value = Integer.parseInt(raw.trim());
            if (value <= 0)
                throw new IllegalArgumentException("invalid " + PROPERTY_PREFIX + key + ": " + raw);
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid " + PROPERTY_PREFIX + key + ": " + raw);
        }
    }
}
