package jodoo.core.store;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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
    private final ConcurrentHashMap<String, AtomicLong> namedSeq = new ConcurrentHashMap<>();
    /** Declared local stored fields per model, indexed by canonical value. */
    private final ConcurrentHashMap<String, Set<String>> indexedFields = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<FieldKey, ConcurrentHashMap<Object, Set<Integer>>> indexes =
            new ConcurrentHashMap<>();
    /** Per-constraint writer locks held until the owning Env transaction ends. */
    private final ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock> uniqueLocks =
            new ConcurrentHashMap<>();

    @Override
    public UniqueLock lockUnique(String model, String constraint) {
        java.util.concurrent.locks.ReentrantLock lock = uniqueLocks.computeIfAbsent(
                model + "\0" + constraint, k -> new java.util.concurrent.locks.ReentrantLock());
        lock.lock();
        return lock::unlock;
    }

    private record FieldKey(String model, String field) {}

    @Override
    public Map<String, Object> get(String model, int id) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        return table == null ? null : table.get(id);
    }

    @Override
    public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        Map<Integer, Map<String, Object>> out = new HashMap<>((int) (ids.size() / 0.75f) + 1);
        for (int id : ids) out.put(id, table == null ? null : table.get(id));
        return out;
    }

    @Override
    public Map<Integer, Map<String, Object>> getAllOfModel(String model) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        return table == null ? new HashMap<>() : new HashMap<>(table);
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
        data.computeIfAbsent(model, k -> new ConcurrentHashMap<>())
                .compute(id, (k, prev) -> {
                    updateIndexes(model, id, prev, snapshot);
                    return snapshot;
                });
        seq.computeIfAbsent(model, k -> new AtomicInteger()).accumulateAndGet(id, Math::max);
    }

    @Override
    public void indexField(String model, String field) {
        Set<String> fields = indexedFields.computeIfAbsent(model, k -> ConcurrentHashMap.newKeySet());
        if (!fields.add(field)) return;
        FieldKey key = new FieldKey(model, field);
        ConcurrentHashMap<Object, Set<Integer>> bucket = indexes.computeIfAbsent(key,
                k -> new ConcurrentHashMap<>());
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        if (table == null) return;
        // Bootstrap registers fields before concurrent traffic; backfill existing rows once.
        for (Map.Entry<Integer, Map<String, Object>> entry : table.entrySet())
            bucket.computeIfAbsent(rowKey(entry.getValue(), field), k -> ConcurrentHashMap.newKeySet())
                    .add(entry.getKey());
    }

    @Override
    public Set<Integer> indexLookup(String model, String field, Object value) {
        ConcurrentHashMap<Object, Set<Integer>> bucket = indexes.get(new FieldKey(model, field));
        if (bucket == null) return null;
        Set<Integer> ids = bucket.get(value);
        return ids == null ? Set.of() : Set.copyOf(ids);
    }

    private static Object rowKey(Map<String, Object> row, String field) {
        return row == null || !row.containsKey(field) ? Store.NULL_KEY
                : Store.indexKey(row.get(field));
    }

    /** Called inside the per-id table.compute so index and row publication stay ordered. */
    private void updateIndexes(String model, int id,
                               Map<String, Object> oldRow, Map<String, Object> newRow) {
        Set<String> fields = indexedFields.get(model);
        if (fields == null || fields.isEmpty()) return;
        for (String field : fields) {
            Object oldKey = rowKey(oldRow, field);
            Object newKey = rowKey(newRow, field);
            if (Objects.equals(oldKey, newKey)) continue;
            ConcurrentHashMap<Object, Set<Integer>> bucket = indexes.get(new FieldKey(model, field));
            if (bucket == null) continue;
            Set<Integer> oldIds = bucket.get(oldKey);
            if (oldIds != null) oldIds.remove(id);
            if (newRow != null)
                bucket.computeIfAbsent(newKey, k -> ConcurrentHashMap.newKeySet()).add(id);
        }
    }

    @Override
    public int nextId(String model) {
        return seq.computeIfAbsent(model, k -> new AtomicInteger()).incrementAndGet();
    }

    @Override
    public long nextSequence(String name, int increment) {
        if (increment < 1) throw new IllegalArgumentException("sequence increment must be >= 1");
        return namedSeq.computeIfAbsent(name, k -> new AtomicLong()).getAndAdd(increment) + 1;
    }

    @Override
    public List<Integer> ids(String model) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        return table == null ? List.of() : new ArrayList<>(table.keySet());
    }

    @Override
    public void delete(String model, int id) {
        ConcurrentHashMap<Integer, Map<String, Object>> table = data.get(model);
        if (table != null) table.compute(id, (k, prev) -> {
            updateIndexes(model, id, prev, null);
            return null;
        });
    }
}
