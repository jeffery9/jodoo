package jodoo.core.http;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * R42 hostile-input rate limiting for bearer-token authentication.
 *
 * <p>One instance belongs to one {@link RpcServer}; there is no process-global
 * mutable state. Buckets are keyed by the SHA-256 digest of the presented
 * credential, never by the credential itself, so a valid token cannot be
 * locked out by another caller's forged header and brute-force attempts stop
 * reaching the hash store after a bounded number of failures. Both the failure
 * budget per credential and the number of tracked buckets are bounded.</p>
 */
public final class TokenRateLimiter {
    public static final int DEFAULT_MAX_FAILURES = 5;
    public static final long DEFAULT_WINDOW_MILLIS = 60_000L;
    public static final int DEFAULT_MAX_BUCKETS = 1024;

    private static final class Bucket {
        int failures;
        long firstFailure;
        Bucket(long now) { firstFailure = now; }
    }

    private final int maxFailures;
    private final long windowMillis;
    private final int maxBuckets;
    private final LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>();

    public TokenRateLimiter() {
        this(DEFAULT_MAX_FAILURES, DEFAULT_WINDOW_MILLIS, DEFAULT_MAX_BUCKETS);
    }

    public TokenRateLimiter(int maxFailures, long windowMillis, int maxBuckets) {
        if (maxFailures < 1 || maxFailures > 1000
                || windowMillis < 1 || windowMillis > 3_600_000L
                || maxBuckets < 1 || maxBuckets > 100_000)
            throw new IllegalArgumentException("invalid token rate-limit bounds");
        this.maxFailures = maxFailures;
        this.windowMillis = windowMillis;
        this.maxBuckets = maxBuckets;
    }

    /** False once this credential has exhausted its failure budget within the window. */
    public synchronized boolean allowed(String credential, long nowMillis) {
        Bucket bucket = buckets.get(key(credential));
        if (bucket == null) return true;
        if (nowMillis - bucket.firstFailure >= windowMillis) {
            buckets.remove(key(credential));
            return true;
        }
        return bucket.failures < maxFailures;
    }

    /** Records one rejected authentication, resetting an expired window first. */
    public synchronized void recordFailure(String credential, long nowMillis) {
        String key = key(credential);
        Bucket bucket = buckets.get(key);
        if (bucket == null || nowMillis - bucket.firstFailure >= windowMillis) {
            bucket = new Bucket(nowMillis);
            buckets.remove(key);
            buckets.put(key, bucket);
        }
        bucket.failures++;
        while (buckets.size() > maxBuckets)
            buckets.remove(buckets.keySet().iterator().next());
    }

    /** A successful authentication clears any accumulated failures. */
    public synchronized void recordSuccess(String credential) {
        buckets.remove(key(credential));
    }

    public synchronized int failures(String credential) {
        Bucket bucket = buckets.get(key(credential));
        return bucket == null ? 0 : bucket.failures;
    }

    public synchronized int tracked() { return buckets.size(); }

    /** Credential-free bounds for diagnostics. */
    public synchronized Map<String, Object> describe() {
        return Map.of("tracked", tracked(), "maxFailures", maxFailures,
                "windowMillis", windowMillis, "maxBuckets", maxBuckets);
    }

    private static String key(String credential) {
        String raw = credential == null ? "" : credential;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
