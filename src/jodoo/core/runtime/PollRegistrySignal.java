package jodoo.core.runtime;

import java.util.function.Consumer;

/**
 * No-op {@link RegistrySignal} for polling-only deployments. Followers converge on
 * the {@link RegistryJournal} head through {@link RegistrySync#sync()} scheduled at
 * {@code registry.syncPollIntervalMillis}.
 */
public final class PollRegistrySignal implements RegistrySignal {
    private final String channel;

    public PollRegistrySignal() { this("jodoo_registry"); }

    public PollRegistrySignal(String channel) {
        if (channel == null || channel.isBlank())
            throw new IllegalArgumentException("signal channel must not be blank");
        this.channel = channel;
    }

    @Override public String channel() { return channel; }
    @Override public String mode() { return "poll"; }
    @Override public void publish(long generation, String node) {}
    @Override public void listen(Consumer<Notification> listener) {}
}
