package jodoo.addons.ai.models;

import jodoo.core.store.Json;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Bounded loopback-friendly HTTP helper for handoff channel protocol adapters
 * (OIDC/OAuth 2.0 token exchange, JWKS retrieval and WeChat API calls). Error
 * messages are generic so URLs, codes, tokens and secrets never leak.
 */
final class HandoffProtocolHttp {
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_BODY_BYTES = 256 * 1024;

    private HandoffProtocolHttp() {}

    static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    static String get(String url) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return body(response);
    }

    static String postForm(String url, Map<String, String> form) throws Exception {
        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (encoded.length() > 0) encoded.append('&');
            encoded.append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encoded.toString(),
                        StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return body(response);
    }

    static String postJson(String url, String json) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json == null ? "{}" : json,
                        StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return body(response);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> jsonObject(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("invalid protocol response");
        Object parsed;
        try {
            parsed = Json.parse(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid protocol response");
        }
        if (!(parsed instanceof Map<?, ?> map))
            throw new IllegalArgumentException("invalid protocol response");
        return (Map<String, Object>) map;
    }

    static long nowEpoch(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                // fall through to the wall clock
            }
        }
        return Instant.now().getEpochSecond();
    }

    static String str(Object raw) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    static long longOf(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }

    private static String body(HttpResponse<String> response) {
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalArgumentException("protocol exchange failed");
        String body = response.body();
        if (body == null || body.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES)
            throw new IllegalArgumentException("protocol exchange failed");
        return body;
    }
}
