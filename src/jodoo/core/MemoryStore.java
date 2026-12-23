package jodoo.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free in-memory {@link Store} built on per-model {@link ConcurrentHashMap} tables
 * and copy-on-write rows. Reads never block each other or writers; {@code get} returns a
 * mutable defensive copy so that {@code Env} may stage and undo row changes without
 * mutating the published snapshot.
 *
 * <p>Atomicity is per-store-operation, not per cross-row {@code Env} transaction;
 * worker state transitions are serialized separately by {@code JobQueue}.</p>
 */
public final class MemoryStore implements Store {
    private final ConcurrentHashMap<String, ConcurrentHashMap<Integer, Map<String, Object>>> data =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> seq = new ConcurrentHashMap<>();

    @Override
    public Map<String, Object> get(String model, int id) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        if (table == null) return null;
        Map<String, Object> rec = table.get(id);
        return rec == null ? null : new LinkedHashMap<>(rec);
    }

    @Override
    public void put(String model, int id, Map<String, Object> row) {
        data.computeIfAbsent(model, k -> new ConcurrentHashMap<>())
                .put(id, new LinkedHashMap<>(row));
        seq.computeIfAbsent(model, k -> new AtomicInteger()).accumulateAndGet(id, Math::max);
    }

    @Override
    public int nextId(String model) {
        return seq.computeIfAbsent(model, k -> new AtomicInteger()).incrementAndGet();
    }

    @Override
    public List<Integer> ids(String model) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        return table == null ? List.of() : new ArrayList<>(table.keySet());
    }

    @Override
    public void delete(String model, int id) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        if (table != null) table.remove(id);
    }
}
