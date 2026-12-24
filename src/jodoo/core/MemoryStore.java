package jodoo.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free in-memory {@link Store} built on per-model {@link ConcurrentHashMap} tables
 * and copy-on-write immutable rows. Reads never block each other or writers and share
 * the published row view; {@code put} replaces the whole row with a new immutable
 * snapshot so that {@code Env} can stage and undo changes without mutating history.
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
        return table == null ? null : table.get(id);
    }

    @Override
    public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) out.put(id, table == null ? null : table.get(id));
        return out;
    }

    @Override
    public boolean immutableRows() { return true; }

    @Override
    public Object getField(String model, int id, String field) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        Map<String, Object> rec = table == null ? null : table.get(id);
        return rec == null ? null : rec.get(field);
    }

    @Override
    public void put(String model, int id, Map<String, Object> row) {
        Map<String, Object> snapshot = Collections.unmodifiableMap(new LinkedHashMap<>(row));
        data.computeIfAbsent(model, k -> new ConcurrentHashMap<>()).put(id, snapshot);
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
