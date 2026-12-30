package jodoo.core.http;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Server-side Odoo-style session store with opaque cookies, expiry and explicit destroy. */
public final class SessionStore {
    public record Session(String id, int uid, Map<String, Object> context,
                          long createdAt, long expiresAt) {
        public Session {
            context = Map.copyOf(context);
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_SESSIONS = 10_000;

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private final long timeoutMillis;
    private final boolean secureCookie;

    public SessionStore(long timeoutMillis, boolean secureCookie) {
        if (timeoutMillis < 1_000) throw new IllegalArgumentException("session timeout must be >= 1000 ms");
        this.timeoutMillis = timeoutMillis;
        this.secureCookie = secureCookie;
    }

    public Session create(int uid, Map<String, Object> context) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        byte[] csrf = new byte[32];
        RANDOM.nextBytes(csrf);
        long now = System.currentTimeMillis();
        Map<String, Object> safeContext = new java.util.LinkedHashMap<>(
                context == null ? Map.of() : context);
        safeContext.put("csrf_token", HexFormat.of().formatHex(csrf));
        Session s = new Session(HexFormat.of().formatHex(bytes), uid, safeContext, now, now + timeoutMillis);
        evictExpired(now);
        if (sessions.size() >= MAX_SESSIONS) {
            Session oldest = null;
            for (Session cur : sessions.values())
                if (oldest == null || cur.createdAt() < oldest.createdAt()) oldest = cur;
            if (oldest != null) sessions.remove(oldest.id(), oldest);
        }
        sessions.put(s.id(), s);
        return s;
    }

    /** Returns the session only when the id is known and unexpired; null otherwise. */
    public Session get(String id) {
        return get(id, System.currentTimeMillis());
    }

    /** Deterministic-clock variant for expiry regressions. */
    public Session get(String id, long nowMillis) {
        if (id == null || id.isBlank()) return null;
        Session s = sessions.get(id);
        if (s == null) return null;
        if (nowMillis >= s.expiresAt()) {
            sessions.remove(id, s);
            return null;
        }
        return s;
    }

    public boolean destroy(String id) {
        return id != null && sessions.remove(id) != null;
    }

    public int size() { return sessions.size(); }

    public String cookie(String sessionId) {
        return "session_id=" + sessionId + "; HttpOnly; SameSite=Lax; Path=/"
                + (secureCookie ? "; Secure" : "");
    }

    public String clearCookie() {
        return "session_id=; HttpOnly; SameSite=Lax; Path=/; Max-Age=0"
                + (secureCookie ? "; Secure" : "");
    }

    /** Extracts session_id from a Cookie header; returns null when absent or malformed. */
    public static String sessionId(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isBlank()) return null;
        for (String part : cookieHeader.split(";")) {
            String[] kv = part.split("=", 2);
            if (kv.length == 2 && "session_id".equals(kv[0].trim())) {
                String value = kv[1].trim();
                return value.matches("[0-9a-f]{64}") ? value : null;
            }
        }
        return null;
    }

    private void evictExpired(long now) {
        sessions.entrySet().removeIf(e -> e.getValue().expiresAt() <= now);
    }
}
