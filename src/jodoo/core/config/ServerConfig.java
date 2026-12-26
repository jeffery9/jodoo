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
    public static final boolean DEFAULT_API_TOKENS_ENABLED = false;
    public static final boolean DEFAULT_WEBHOOKS_ENABLED = false;
    public static final boolean DEFAULT_BUS_ENABLED = false;
    public static final int DEFAULT_BUS_PORT = 0;
    public static final int DEFAULT_BUS_MAX_CONNECTIONS = 64;
    public static final int DEFAULT_BUS_MAX_FRAME_BYTES = 65_536;
    public static final long DEFAULT_BUS_PING_INTERVAL_MILLIS = 30_000L;
    public static final long DEFAULT_BUS_LONGPOLL_TIMEOUT_MILLIS = 30_000L;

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
    private final boolean apiTokensEnabled;
    private final boolean webhooksEnabled;
    private final String tlsKeystore;
    private final String tlsKeystorePassword;
    private final boolean busEnabled;
    private final int busPort;
    private final int busMaxConnections;
    private final int busMaxFrameBytes;
    private final long busPingIntervalMillis;
    private final long busLongPollTimeoutMillis;
    private final String dbName;
    private final String dbFilter;
    private final String dbList;
    private final int maxDatabases;
    private final String filestoreDir;
    private final boolean aiEnabled;
    private final String aiEndpoint;
    private final String aiModel;
    private final String aiApiKey;
    private final long aiTimeoutMillis;
    private final int aiMaxIterations;

    private ServerConfig(Builder b) { this.host = b.host; this.port = b.port; this.maxConnections = b.maxConnections;
        this.maxRequests = b.maxRequests; this.permitWaitMillis = b.permitWaitMillis;
        this.requestTimeoutMillis = b.requestTimeoutMillis; this.drainTimeoutMillis = b.drainTimeoutMillis;
        this.maxBodyBytes = b.maxBodyBytes; this.workers = b.workers;
        this.directDispatch = b.directDispatch; this.httpEnabled = b.httpEnabled;
        this.authMode = b.authMode; this.sessionTimeoutMillis = b.sessionTimeoutMillis;
        this.tlsEnabled = b.tlsEnabled; this.apiTokensEnabled = b.apiTokensEnabled;
        this.webhooksEnabled = b.webhooksEnabled;
        this.tlsKeystore = b.tlsKeystore;
        this.tlsKeystorePassword = b.tlsKeystorePassword;
        this.busEnabled = b.busEnabled; this.busPort = b.busPort;
        this.busMaxConnections = b.busMaxConnections; this.busMaxFrameBytes = b.busMaxFrameBytes;
        this.busPingIntervalMillis = b.busPingIntervalMillis;
        this.busLongPollTimeoutMillis = b.busLongPollTimeoutMillis;
        this.dbName = b.dbName; this.dbFilter = b.dbFilter;
        this.dbList = b.dbList; this.maxDatabases = b.maxDatabases;
        this.filestoreDir = b.filestoreDir;
        this.aiEnabled = b.aiEnabled; this.aiEndpoint = b.aiEndpoint;
        this.aiModel = b.aiModel; this.aiApiKey = b.aiApiKey;
        this.aiTimeoutMillis = b.aiTimeoutMillis; this.aiMaxIterations = b.aiMaxIterations; }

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
    public boolean apiTokensEnabled() { return apiTokensEnabled; }
    public boolean webhooksEnabled() { return webhooksEnabled; }
    public String tlsKeystore() { return tlsKeystore; }
    public String tlsKeystorePassword() { return tlsKeystorePassword; }
    public boolean busEnabled() { return busEnabled; }
    public int busPort() { return busPort; }
    public int busMaxConnections() { return busMaxConnections; }
    public int busMaxFrameBytes() { return busMaxFrameBytes; }
    public long busPingIntervalMillis() { return busPingIntervalMillis; }
    public long busLongPollTimeoutMillis() { return busLongPollTimeoutMillis; }
    public String dbName() { return dbName; }
    public String dbFilter() { return dbFilter; }
    public String dbList() { return dbList; }
    public int maxDatabases() { return maxDatabases; }
    public String filestoreDir() { return filestoreDir; }
    public boolean aiEnabled() { return aiEnabled; }
    public String aiEndpoint() { return aiEndpoint; }
    public String aiModel() { return aiModel; }
    public String aiApiKey() { return aiApiKey; }
    public long aiTimeoutMillis() { return aiTimeoutMillis; }
    public int aiMaxIterations() { return aiMaxIterations; }

    public Builder toBuilder() {
        return new Builder().host(host).port(port).maxConnections(maxConnections)
                .maxRequests(maxRequests).permitWaitMillis(permitWaitMillis)
                .requestTimeoutMillis(requestTimeoutMillis).drainTimeoutMillis(drainTimeoutMillis)
                .maxBodyBytes(maxBodyBytes).workers(workers).directDispatch(directDispatch)
                .httpEnabled(httpEnabled).authMode(authMode).sessionTimeoutMillis(sessionTimeoutMillis)
                .tlsEnabled(tlsEnabled).apiTokensEnabled(apiTokensEnabled)
                .webhooksEnabled(webhooksEnabled).tlsKeystore(tlsKeystore)
                .tlsKeystorePassword(tlsKeystorePassword)
                .busEnabled(busEnabled).busPort(busPort).busMaxConnections(busMaxConnections)
                .busMaxFrameBytes(busMaxFrameBytes).busPingIntervalMillis(busPingIntervalMillis)
                .busLongPollTimeoutMillis(busLongPollTimeoutMillis)
                .dbName(dbName).dbFilter(dbFilter).dbList(dbList).maxDatabases(maxDatabases)
                .filestoreDir(filestoreDir)
                .aiEnabled(aiEnabled).aiEndpoint(aiEndpoint).aiModel(aiModel).aiApiKey(aiApiKey)
                .aiTimeoutMillis(aiTimeoutMillis).aiMaxIterations(aiMaxIterations);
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
        private boolean apiTokensEnabled = DEFAULT_API_TOKENS_ENABLED;
        private boolean webhooksEnabled = DEFAULT_WEBHOOKS_ENABLED;
        private String tlsKeystore = "";
        private String tlsKeystorePassword = "";
        private boolean busEnabled = DEFAULT_BUS_ENABLED;
        private int busPort = DEFAULT_BUS_PORT;
        private int busMaxConnections = DEFAULT_BUS_MAX_CONNECTIONS;
        private int busMaxFrameBytes = DEFAULT_BUS_MAX_FRAME_BYTES;
        private long busPingIntervalMillis = DEFAULT_BUS_PING_INTERVAL_MILLIS;
        private long busLongPollTimeoutMillis = DEFAULT_BUS_LONGPOLL_TIMEOUT_MILLIS;
        private String dbName = "";
        private String dbFilter = "^.*$";
        private String dbList = "";
        private int maxDatabases = 16;
        private String filestoreDir = "";
        private boolean aiEnabled = false;
        private String aiEndpoint = "";
        private String aiModel = "";
        private String aiApiKey = "";
        private long aiTimeoutMillis = 30_000L;
        private int aiMaxIterations = 8;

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
        public Builder apiTokensEnabled(boolean v) { apiTokensEnabled = v; return this; }
        public Builder webhooksEnabled(boolean v) { webhooksEnabled = v; return this; }
        public Builder tlsKeystore(String v) { tlsKeystore = v; return this; }
        public Builder tlsKeystorePassword(String v) { tlsKeystorePassword = v; return this; }
        public Builder busEnabled(boolean v) { busEnabled = v; return this; }
        public Builder busPort(int v) { busPort = v; return this; }
        public Builder busMaxConnections(int v) { busMaxConnections = v; return this; }
        public Builder busMaxFrameBytes(int v) { busMaxFrameBytes = v; return this; }
        public Builder busPingIntervalMillis(long v) { busPingIntervalMillis = v; return this; }
        public Builder busLongPollTimeoutMillis(long v) { busLongPollTimeoutMillis = v; return this; }
        public Builder dbName(String v) { dbName = v; return this; }
        public Builder dbFilter(String v) { dbFilter = v; return this; }
        public Builder dbList(String v) { dbList = v; return this; }
        public Builder maxDatabases(int v) { maxDatabases = v; return this; }
        public Builder filestoreDir(String v) { filestoreDir = v; return this; }
        public Builder aiEnabled(boolean v) { aiEnabled = v; return this; }
        public Builder aiEndpoint(String v) { aiEndpoint = v; return this; }
        public Builder aiModel(String v) { aiModel = v; return this; }
        public Builder aiApiKey(String v) { aiApiKey = v; return this; }
        public Builder aiTimeoutMillis(long v) { aiTimeoutMillis = v; return this; }
        public Builder aiMaxIterations(int v) { aiMaxIterations = v; return this; }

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
            if (busPort < 0 || busPort > 65535) throw new IllegalArgumentException("invalid busPort: " + busPort);
            if (dbName != null && !dbName.isBlank() && !dbName.matches("[a-z][a-z0-9_]{0,62}"))
                throw new IllegalArgumentException("invalid dbName: " + dbName);
            if (dbFilter == null || dbFilter.length() > 256 || dbFilter.contains("(?")
                    || dbFilter.contains("\\"))
                throw new IllegalArgumentException("invalid dbFilter: " + dbFilter);
            try { java.util.regex.Pattern.compile(dbFilter); }
            catch (java.util.regex.PatternSyntaxException e) {
                throw new IllegalArgumentException("invalid dbFilter: " + e.getMessage());
            }
            if (maxDatabases < 1 || maxDatabases > 256)
                throw new IllegalArgumentException("invalid maxDatabases: " + maxDatabases);
            if (aiEnabled && (aiEndpoint == null || !aiEndpoint.startsWith("http")))
                throw new IllegalArgumentException("ai.provider.endpoint must be an http(s) URL when ai.enabled");
            if (aiTimeoutMillis < 100 || aiMaxIterations < 1 || aiMaxIterations > 64)
                throw new IllegalArgumentException("invalid ai timeout or iteration bound");
            if (busMaxConnections < 1 || busMaxFrameBytes < 64)
                throw new IllegalArgumentException("bus connection and frame limits are too small");
            if (busPingIntervalMillis < 1_000 || busLongPollTimeoutMillis < 0)
                throw new IllegalArgumentException("bus timeouts must be positive");
            return new ServerConfig(this);
        }
    }
}
