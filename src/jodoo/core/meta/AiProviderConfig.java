package jodoo.core.meta;

import java.net.URI;
import java.util.regex.Pattern;

/**
 * Validated configuration of an OpenAI-compatible model provider stored as an
 * active {@code ai.provider} management record. The type lives in {@code meta}
 * and carries only neutral data so core and addon validation share the same
 * contract without leaking the access token through {@link #toString()}.
 */
public record AiProviderConfig(String name, String description, String url, String model,
                               String accessToken, int timeoutMillis) {
    public static final int MAX_DESCRIPTION = 256;
    public static final int MAX_URL = 2_048;
    public static final int MAX_MODEL = 128;
    public static final int MAX_ACCESS_TOKEN = 4_096;
    public static final int DEFAULT_TIMEOUT_MILLIS = 30_000;
    public static final int MIN_TIMEOUT_MILLIS = 100;
    public static final int MAX_TIMEOUT_MILLIS = 600_000;
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    public AiProviderConfig {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid AI provider name: " + name);
        if (description != null && description.isBlank()) description = null;
        if (description != null && description.length() > MAX_DESCRIPTION)
            throw new IllegalArgumentException("AI provider description is too long");
        String normalizedUrl = url == null ? null : url.trim();
        if (normalizedUrl == null || normalizedUrl.isEmpty())
            throw new IllegalArgumentException("AI provider URL is required");
        if (normalizedUrl.length() > MAX_URL)
            throw new IllegalArgumentException("AI provider URL is too long");
        URI uri;
        try {
            uri = URI.create(normalizedUrl);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid AI provider URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!"http".equals(scheme) && !"https".equals(scheme))
            throw new IllegalArgumentException("AI provider URL must be an http(s) URL");
        if (uri.getHost() == null || uri.getHost().isBlank())
            throw new IllegalArgumentException("AI provider URL must include a host");
        if (uri.getRawUserInfo() != null)
            throw new IllegalArgumentException("AI provider URL must not embed credentials");
        url = normalizedUrl;
        if (model == null || model.isBlank()) model = "default";
        else model = model.trim();
        if (model.length() > MAX_MODEL || containsControl(model))
            throw new IllegalArgumentException("invalid AI provider model");
        if (accessToken == null || accessToken.isBlank()) accessToken = null;
        else accessToken = accessToken.trim();
        if (accessToken != null
                && (accessToken.length() > MAX_ACCESS_TOKEN || containsControl(accessToken)))
            throw new IllegalArgumentException("invalid AI provider access token");
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS)
            throw new IllegalArgumentException("AI provider timeoutMillis is out of range");
    }

    /** Whether an access token is configured; callers never receive it from descriptors. */
    public boolean hasAccessToken() { return accessToken != null; }

    /** Redacts the access token so diagnostics and exception messages stay secret-free. */
    @Override
    public String toString() {
        return "AiProviderConfig[name=" + name + ", description=" + description
                + ", url=" + url + ", model=" + model + ", accessToken="
                + (accessToken == null ? "null" : "******")
                + ", timeoutMillis=" + timeoutMillis + "]";
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }
}
