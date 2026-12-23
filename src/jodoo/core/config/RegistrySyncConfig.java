package jodoo.core.config;

import java.util.Locale;
import java.util.UUID;

/** Immutable startup settings for cross-worker registry generation synchronization. */
public final class RegistrySyncConfig {
    public static final boolean DEFAULT_ENABLED = false;
    public static final int DEFAULT_POLL_INTERVAL_MILLIS = 500;
    public static final String DEFAULT_NOTIFY_CHANNEL = "jodoo_registry";
    public static final long DEFAULT_NOTIFY_POLL_MILLIS = 100;

    /** Cross-process wakeup mode layered on top of the durable journal. */
    public enum NotifyMode {
        POLL("poll"),
        PG_NOTIFY("pg_notify");

        private final String key;
        NotifyMode(String key) { this.key = key; }
        public String key() { return key; }

        public static NotifyMode parse(String value) {
            if (value == null) throw new IllegalArgumentException("registry.notifyMode must not be blank");
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (NotifyMode mode : values())
                if (mode.key.equals(normalized)) return mode;
            throw new IllegalArgumentException("invalid registry.notifyMode: " + value);
        }
    }

    private final boolean enabled;
    private final String nodeId;
    private final int pollIntervalMillis;
    private final boolean syncOnStart;
    private final NotifyMode notifyMode;
    private final String notifyChannel;
    private final long notifyPollMillis;

    private RegistrySyncConfig(Builder b) {
        this.enabled = b.enabled;
        this.nodeId = b.nodeId;
        this.pollIntervalMillis = b.pollIntervalMillis;
        this.syncOnStart = b.syncOnStart;
        this.notifyMode = b.notifyMode;
        this.notifyChannel = b.notifyChannel;
        this.notifyPollMillis = b.notifyPollMillis;
    }

    public static RegistrySyncConfig defaults() { return new Builder().build(); }
    public static Builder builder() { return new Builder(); }

    public boolean enabled() { return enabled; }
    public String nodeId() { return nodeId; }
    public int pollIntervalMillis() { return pollIntervalMillis; }
    public boolean syncOnStart() { return syncOnStart; }
    public NotifyMode notifyMode() { return notifyMode; }
    public String notifyChannel() { return notifyChannel; }
    public long notifyPollMillis() { return notifyPollMillis; }

    public Builder toBuilder() {
        return new Builder().enabled(enabled).nodeId(nodeId)
                .pollIntervalMillis(pollIntervalMillis).syncOnStart(syncOnStart)
                .notifyMode(notifyMode).notifyChannel(notifyChannel)
                .notifyPollMillis(notifyPollMillis);
    }

    public static final class Builder {
        private boolean enabled = DEFAULT_ENABLED;
        private String nodeId = "node-" + UUID.randomUUID();
        private int pollIntervalMillis = DEFAULT_POLL_INTERVAL_MILLIS;
        private boolean syncOnStart = true;
        private NotifyMode notifyMode = NotifyMode.POLL;
        private String notifyChannel = DEFAULT_NOTIFY_CHANNEL;
        private long notifyPollMillis = DEFAULT_NOTIFY_POLL_MILLIS;

        public Builder enabled(boolean v) { enabled = v; return this; }
        public Builder nodeId(String v) { nodeId = v; return this; }
        public Builder pollIntervalMillis(int v) { pollIntervalMillis = v; return this; }
        public Builder syncOnStart(boolean v) { syncOnStart = v; return this; }
        public Builder notifyMode(NotifyMode v) { notifyMode = v; return this; }
        public Builder notifyMode(String v) { notifyMode = NotifyMode.parse(v); return this; }
        public Builder notifyChannel(String v) { notifyChannel = v; return this; }
        public Builder notifyPollMillis(long v) { notifyPollMillis = v; return this; }

        public RegistrySyncConfig build() {
            if (nodeId == null || nodeId.isBlank())
                throw new IllegalArgumentException("registry.nodeId must not be blank");
            if (pollIntervalMillis < 50 || pollIntervalMillis > 60000)
                throw new IllegalArgumentException("invalid registry.syncPollIntervalMillis: " + pollIntervalMillis);
            if (notifyMode == null)
                throw new IllegalArgumentException("registry.notifyMode must not be blank");
            if (notifyChannel == null || !notifyChannel.matches("[a-z_][a-z0-9_]{0,62}"))
                throw new IllegalArgumentException("invalid registry.notifyChannel: " + notifyChannel);
            if (notifyPollMillis < 10 || notifyPollMillis > 5000)
                throw new IllegalArgumentException("invalid registry.notifyPollMillis: " + notifyPollMillis);
            return new RegistrySyncConfig(this);
        }
    }
}
