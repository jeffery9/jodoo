package jodoo.core.runtime;

import jodoo.core.meta.Registry;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Tracks which (Registry, Store) pairs have already been settled by
 * {@code Env.bootstrap}. Instance-scoped to a {@link RegistryManager}, so a
 * generation is settled once per store locally without static mutable state or
 * cross-process assumptions; a new generation is always settled again.
 */
public final class BootstrapLedger {
    private final WeakHashMap<Registry, Set<Store>> settled = new WeakHashMap<>();

    /** True when defaults and stored computes have not yet been settled for this pair. */
    public synchronized boolean requiresBootstrap(Registry reg, Store store) {
        return !storesFor(reg).contains(store);
    }

    /** Marks a successfully settled pair; callers must only mark after commit. */
    public synchronized void markSettled(Registry reg, Store store) {
        storesFor(reg).add(store);
    }

    private Set<Store> storesFor(Registry reg) {
        return settled.computeIfAbsent(reg,
                k -> Collections.newSetFromMap(new IdentityHashMap<>()));
    }
}
