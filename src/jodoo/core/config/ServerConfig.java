package jodoo.core.config;

/** Immutable admission and lifecycle limits for {@link JodooServer}. */
public final class ServerConfig {
    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 0;
    public static final int DEFAULT_MAX_CONNECTIONS = 256;
    public static final int DEFAULT_MAX_REQUESTS = 32;
    public static final long DEFAULT_PERMIT_WAIT_MILLIS = 5_000L;
    public static final long DEFAULT_REQUEST_TIMEOUT_MILLIS = 120_000L;
    public static final long DEFAULT_DRAIN_TIMEOUT_MILLIS = 10_000L;
    public static final int DEFAULT_MAX_BODY_BYTES = 4 * 1024 * 1024;
    public static final String DEFAULT_AUTH_MODE = "none";
    public static final long DEFAULT_SESSION_TIMEOUT_MILLIS = 1_800_000L;

    private final String host;
    private final int port;
    private final int maxConnections;
    private final int maxRequests;
    private final long permitWaitMillis;
    private final long requestTimeoutMillis;
    private final long drainTimeoutMillis;
    private final int maxBodyBytes;
    private final int workers;
    private final boolean directDispatch;
    private final boolean httpEnabled;
    private final String authMode;
    private final long sessionTimeoutMillis;
    private final boolean tlsEnabled;
    private final String tlsKeystore;
    private final String tlsKeystorePassword;

    private ServerConfig(Builder b) { this.host = b.host; this.port = b.port; this.maxConnections = b.maxConnections;
        this.maxRequests = b.maxRequests; this.permitWaitMillis = b.permitWaitMillis;
        this.requestTimeoutMillis = b.requestTimeoutMillis; this.drainTimeoutMillis = b.drainTimeoutMillis;
        this.maxBodyBytes = b.maxBodyBytes; this.workers = b.workers;
        this.directDispatch = b.directDispatch; this.httpEnabled = b.httpEnabled;
        this.authMode = b.authMode; this.sessionTimeoutMillis = b.sessionTimeoutMillis;
        this.tlsEnabled = b.tlsEnabled; this.tlsKeystore = b.tlsKeystore;
        this.tlsKeystorePassword = b.tlsKeystorePassword; }

    public static ServerConfig defaults() { return new Builder().build(); }
    public static Builder builder() { return new Builder(); }

    public String host() { return host; }
    public int port() { return port; }
    public int maxConnections() { return maxConnections; }
    public int maxRequests() { return maxRequests; }
    public long permitWaitMillis() { return permitWaitMillis; }
    public long requestTimeoutMillis() { return requestTimeoutMillis; }
    public long drainTimeoutMillis() { return drainTimeoutMillis; }
    public int maxBodyBytes() { return maxBodyBytes; }
    public int workers() { return workers; }
    public boolean directDispatch() { return directDispatch; }
    public boolean httpEnabled() { return httpEnabled; }
    public String authMode() { return authMode; }
    public long sessionTimeoutMillis() { return sessionTimeoutMillis; }
    public boolean tlsEnabled() { return tlsEnabled; }
    public String tlsKeystore() { return tlsKeystore; }
    public String tlsKeystorePassword() { return tlsKeystorePassword; }

    public Builder toBuilder() {
        return new Builder().host(host).port(port).maxConnections(maxConnections)
                .maxRequests(maxRequests).permitWaitMillis(permitWaitMillis)
                .requestTimeoutMillis(requestTimeoutMillis).drainTimeoutMillis(drainTimeoutMillis)
                .maxBodyBytes(maxBodyBytes).workers(workers).directDispatch(directDispatch)
                .httpEnabled(httpEnabled).authMode(authMode).sessionTimeoutMillis(sessionTimeoutMillis)
                .tlsEnabled(tlsEnabled).tlsKeystore(tlsKeystore)
                .tlsKeystorePassword(tlsKeystorePassword);
    }

    public static final class Builder {
        private String host = DEFAULT_HOST;
        private int port = DEFAULT_PORT;
        private int maxConnections = DEFAULT_MAX_CONNECTIONS;
        private int maxRequests = DEFAULT_MAX_REQUESTS;
        private long permitWaitMillis = DEFAULT_PERMIT_WAIT_MILLIS;
        private long requestTimeoutMillis = DEFAULT_REQUEST_TIMEOUT_MILLIS;
        private long drainTimeoutMillis = DEFAULT_DRAIN_TIMEOUT_MILLIS;
        private int maxBodyBytes = DEFAULT_MAX_BODY_BYTES;
        private int workers = Math.max(4, Math.min(32, Runtime.getRuntime().availableProcessors() * 2));
        private boolean directDispatch = false;
        private boolean httpEnabled = true;
        private String authMode = DEFAULT_AUTH_MODE;
        private long sessionTimeoutMillis = DEFAULT_SESSION_TIMEOUT_MILLIS;
        private boolean tlsEnabled = false;
        private String tlsKeystore = "";
        private String tlsKeystorePassword = "";

        public Builder host(String v) { host = v; return this; }
        public Builder port(int v) { port = v; return this; }
        public Builder maxConnections(int v) { maxConnections = v; return this; }
        public Builder maxRequests(int v) { maxRequests = v; return this; }
        public Builder permitWaitMillis(long v) { permitWaitMillis = v; return this; }
        public Builder requestTimeoutMillis(long v) { requestTimeoutMillis = v; return this; }
        public Builder drainTimeoutMillis(long v) { drainTimeoutMillis = v; return this; }
        public Builder maxBodyBytes(int v) { maxBodyBytes = v; return this; }
        public Builder workers(int v) { workers = v; return this; }
        public Builder directDispatch(boolean v) { directDispatch = v; return this; }
        public Builder httpEnabled(boolean v) { httpEnabled = v; return this; }
        public Builder authMode(String v) { authMode = v; return this; }
        public Builder sessionTimeoutMillis(long v) { sessionTimeoutMillis = v; return this; }
        public Builder tlsEnabled(boolean v) { tlsEnabled = v; return this; }
        public Builder tlsKeystore(String v) { tlsKeystore = v; return this; }
        public Builder tlsKeystorePassword(String v) { tlsKeystorePassword = v; return this; }

        public ServerConfig build() {
            if (host == null || host.isBlank()) throw new IllegalArgumentException("host must not be blank");
            if (port < 0 || port > 65535) throw new IllegalArgumentException("invalid port: " + port);
            if (maxConnections < 1 || maxRequests < 1 || workers < 1)
                throw new IllegalArgumentException("connection, request and worker limits must be positive");
            if (permitWaitMillis < 0 || requestTimeoutMillis < 1 || drainTimeoutMillis < 0 || maxBodyBytes < 1)
                throw new IllegalArgumentException("timeouts and body limit must be positive");
            if (!"none".equals(authMode) && !"user".equals(authMode))
                throw new IllegalArgumentException("authMode must be none or user: " + authMode);
            if (sessionTimeoutMillis < 1_000)
                throw new IllegalArgumentException("sessionTimeoutMillis must be >= 1000");
            if (tlsEnabled && (tlsKeystore == null || tlsKeystore.isBlank()))
                throw new IllegalArgumentException("tlsKeystore is required when tlsEnabled");
            return new ServerConfig(this);
        }
    }
}
