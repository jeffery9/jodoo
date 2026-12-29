package jodoo.addons.ai.models;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded fixed-window request rate limiter for Agent Handoff Page endpoints
 * (JAH-AUDIT-001). Buckets are keyed by a SHA-256 digest of the bucket scope
 * and credential so plaintext page tokens, session tokens and CSRF tokens are
 * never stored. One instance belongs to one store; the number of tracked
 * buckets is bounded and expired windows are replaced on access.
 */
public final class HandoffRateLimiter {
    public static final int DEFAULT_MAX_BUCKETS = 4096;

    private record Bucket(long startMillis, int count) {}

    private final int maxRequests;
    private final long windowMillis;
    private final int maxBuckets;
    private final LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>();

    public HandoffRateLimiter(int maxRequests, int windowSeconds) {
        this(maxRequests, windowSeconds, DEFAULT_MAX_BUCKETS);
    }

    public HandoffRateLimiter(int maxRequests, int windowSeconds, int maxBuckets) {
        if (maxRequests < 1 || maxRequests > 1_000_000)
            throw new IllegalArgumentException("invalid rate-limit request budget");
        if (windowSeconds < 1 || windowSeconds > 86_400)
            throw new IllegalArgumentException("invalid rate-limit window");
        if (maxBuckets < 1 || maxBuckets > 100_000)
            throw new IllegalArgumentException("invalid rate-limit bucket bound");
        this.maxRequests = maxRequests;
        this.windowMillis = windowSeconds * 1000L;
        this.maxBuckets = maxBuckets;
    }

    /**
     * Counts one request against the named bucket and returns 0 when allowed or
     * the Retry-After delay in whole seconds when the budget is exhausted.
     */
    public synchronized int check(String scope, String credential, Instant now) {
        long nowMillis = (now == null ? Instant.now() : now).toEpochMilli();
        String key = digest((scope == null ? "" : scope) + "\u0000"
                + (credential == null ? "" : credential));
        Bucket bucket = buckets.get(key);
        if (bucket == null || nowMillis - bucket.startMillis >= windowMillis) {
            buckets.remove(key);
            buckets.put(key, new Bucket(nowMillis, 1));
            prune();
            return 0;
        }
        int next = bucket.count + 1;
        buckets.put(key, new Bucket(bucket.startMillis, next));
        if (next <= maxRequests) return 0;
        long remaining = bucket.startMillis + windowMillis - nowMillis;
        return (int) Math.max(1L, (remaining + 999L) / 1000L);
    }

    /**
     * Counts one request against every provided {@code scope -> credential}
     * bucket and returns the largest Retry-After delay, or 0 when every bucket
     * allows the request.
     */
    public synchronized int checkAll(Map<String, String> scopedCredentials, Instant now) {
        int retryAfter = 0;
        if (scopedCredentials == null) return 0;
        for (Map.Entry<String, String> entry : scopedCredentials.entrySet())
            retryAfter = Math.max(retryAfter, check(entry.getKey(), entry.getValue(), now));
        return retryAfter;
    }

    public int maxRequests() { return maxRequests; }

    public long windowMillis() { return windowMillis; }

    public synchronized int tracked() { return buckets.size(); }

    private void prune() {
        while (buckets.size() > maxBuckets)
            buckets.remove(buckets.keySet().iterator().next());
    }

    private static String digest(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
