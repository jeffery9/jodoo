package jodoo.core.http;

import java.util.Map;

/** Odoo-style {@code request.session} facade over the existing {@link SessionStore}. */
public final class Session {
    /** Credential verifier supplied by the host; returns a positive uid or 0 on denial. */
    @FunctionalInterface
    public interface Authenticator {
        int authenticate(String db, String login, String password);
    }

    private final int uid;
    private final String db;
    private final String sessionId;
    private final Map<String, Object> context;
    private final SessionStore store;
    private final Authenticator authenticator;

    Session(int uid, String db, String sessionId, Map<String, Object> context,
            SessionStore store, Authenticator authenticator) {
        this.uid = uid;
        this.db = db;
        this.sessionId = sessionId;
        this.context = context == null ? Map.of() : Map.copyOf(context);
        this.store = store;
        this.authenticator = authenticator;
    }

    public int uid() { return uid; }

    public String db() { return db; }

    public String session_id() { return sessionId; }

    public Map<String, Object> context() { return context; }

    /** Verifies credentials through the host authenticator; returns a positive uid or 0. */
    public int authenticate(String dbName, String login, String password) {
        if (authenticator == null || login == null || password == null) return 0;
        return authenticator.authenticate(dbName, login, password);
    }

    /** Destroys the current server-side session; returns false when no store is bound. */
    public boolean logout() {
        return store != null && sessionId != null && store.destroy(sessionId);
    }
}
