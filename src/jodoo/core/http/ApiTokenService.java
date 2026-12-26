package jodoo.core.http;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;
import jodoo.core.res.ResDefs;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * R42 identity-scoped, revocable API credentials for agents and integrations.
 *
 * <p>A token belongs to a {@code res.users} row (Odoo's employee/user separation keeps
 * {@code hr.employee.user_id} as the only bridge). Only the SHA-256 hash of the opaque
 * secret is persisted in {@code res.users.apikeys}; the plaintext is returned once by
 * {@link #issue}. Verification is constant-time and fails closed on malformed headers,
 * expired rows, unknown hashes and mismatched scopes.</p>
 */
public final class ApiTokenService {
    public static final String MODEL = ResDefs.RES_USERS_APIKEYS;
    public static final String SCOPE_RPC = "rpc";
    public static final String SCOPE_ADMIN = "admin";
    private static final String BEARER = "Bearer ";
    private static final int SECRET_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiTokenService() {}

    /** Issues a token; only its SHA-256 hash and the declared expiry/scope are stored. */
    public static String issue(Env root, int userId, String name, String scope,
                               Instant expiresAt) throws Exception {
        if (root == null) throw new IllegalArgumentException("root env is required");
        if (userId <= 0) throw new IllegalArgumentException("token requires a user");
        if (name == null || name.isBlank() || name.length() > 128)
            throw new IllegalArgumentException("token name is required");
        String effectiveScope = scope == null || scope.isBlank() ? "" : scope;
        if (!effectiveScope.isEmpty() && !effectiveScope.matches("[A-Za-z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException("invalid token scope");
        if (expiresAt == null || !expiresAt.isAfter(Instant.now()))
            throw new IllegalArgumentException("token expiry must be in the future");
        byte[] raw = new byte[SECRET_BYTES];
        RANDOM.nextBytes(raw);
        String secret = HexFormat.of().formatHex(raw);
        root.create(MODEL, Map.of("name", name, "user_id", userId,
                "scope", effectiveScope, "expiration_date", expiresAt.toString(),
                "key_hash", hash(secret)));
        return secret;
    }

    /** Returns the SHA-256 hex digest of a token secret; malformed secrets are rejected. */
    public static String hash(String secret) {
        if (secret == null || !secret.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("invalid token secret");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String bearer(String secret) { return BEARER + secret; }

    /** Revokes a token row; true only when the row existed. */
    public static boolean revoke(Env root, int id) {
        if (root == null || id <= 0 || root.readRaw(MODEL, id, "key_hash") == null) return false;
        root.unlink(MODEL, List.of(id));
        return true;
    }

    /**
     * Replaces a token in one transaction: revokes the old row and issues a new secret
     * for the same user. A failed issue rolls the revocation back, so rotation is atomic.
     */
    public static String rotate(Env root, String oldSecret, String scope,
                                Instant expiresAt) throws Exception {
        List<Map<String, Object>> matches = matchingRows(root, bearer(oldSecret));
        if (matches.isEmpty()) throw new IllegalArgumentException("unknown token");
        Map<String, Object> row = matches.get(0);
        int id = ((Number) row.get("id")).intValue();
        int uid = row.get("user_id") instanceof Number u ? u.intValue() : 0;
        String name = String.valueOf(row.get("name"));
        return root.inTransaction(() -> {
            revoke(root, id);
            return issue(root, uid, name, scope, expiresAt);
        });
    }

    /** Returns the token's user id, or null when no valid token grants the required scope. */
    public static Integer authenticate(Env root, String authorization, String requiredScope,
                                       long nowMillis) {
        if (root == null) return null;
        Neutralization.assertInboundAllowed(root, "auth.api_token");
        Integer uid = null;
        for (Map<String, Object> row : matchingRows(root, authorization)) {
            if (!scopeMatches(String.valueOf(row.get("scope")), requiredScope)) continue;
            if (!expiryAllows(String.valueOf(row.get("expiration_date")), nowMillis)) continue;
            if (row.get("user_id") instanceof Number u && u.intValue() > 0) uid = u.intValue();
        }
        return uid;
    }

    /** Rows whose stored hash matches the presented secret, compared in constant time. */
    private static List<Map<String, Object>> matchingRows(Env root, String authorization) {
        String secret = parseBearer(authorization);
        if (secret == null) return List.of();
        byte[] presented = parseHex(hash(secret));
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> row : root.searchRead(MODEL, List.of(),
                List.of("name", "user_id", "scope", "expiration_date"))) {
            if (!(row.get("id") instanceof Number n)) continue;
            byte[] expected = parseHex(String.valueOf(root.readRaw(MODEL, n.intValue(), "key_hash")));
            if (expected != null && MessageDigest.isEqual(expected, presented)) matches.add(row);
        }
        return matches;
    }

    private static String parseBearer(String authorization) {
        if (authorization == null || !authorization.startsWith(BEARER)) return null;
        String secret = authorization.substring(BEARER.length());
        return secret.matches("[0-9a-f]{64}") ? secret : null;
    }

    private static byte[] parseHex(String value) {
        if (value == null) return null;
        try {
            byte[] decoded = HexFormat.of().parseHex(value);
            return decoded.length == 32 ? decoded : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** An empty stored scope grants every scope; everything else must match exactly. */
    private static boolean scopeMatches(String stored, String required) {
        if (stored == null || stored.isEmpty() || "null".equals(stored)) return true;
        return required != null && stored.equals(required);
    }

    private static boolean expiryAllows(String raw, long nowMillis) {
        if (raw == null || raw.isBlank() || "null".equals(raw)) return false;
        try {
            return Instant.parse(raw).toEpochMilli() > nowMillis;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
