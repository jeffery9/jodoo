package jodoo.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generic JSONB-style record storage: no DDL when models change.
 *
 * <p>Rows returned by {@link #get} and {@link #getAll} are read-only snapshots;
 * callers must copy before mutating and publish the new row with {@link #put}.
 * This allows in-memory stores to share immutable rows instead of copying on read.</p>
 */
public interface Store {
    Map<String, Object> get(String model, int id);

    /** Batch read; stores with a multi-row query override this to avoid per-row round trips. */
    default Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) out.put(id, get(model, id));
        return out;
    }

    /** Reads a single field without requiring callers to materialise the whole row. */
    default Object getField(String model, int id, String field) {
        Map<String, Object> row = get(model, id);
        return row == null ? null : row.get(field);
    }

    /** Whether rows returned by this store are immutable and safe to retain in undo logs. */
    default boolean immutableRows() { return false; }

    /** Sentinel canonical key for a missing or null field value. */
    Object NULL_KEY = new Object() {
        @Override public String toString() { return "NULL"; }
    };

    /**
     * Canonical key for equality indexes. Numeric equality follows {@link Domain}'s
     * numeric comparison (numbers, booleans and numeric strings collapse to one value)
     * so an index lookup never misses a row that {@code Domain.eq} would match.
     */
    static Object indexKey(Object value) {
        if (value == null) return NULL_KEY;
        if (value instanceof Number || value instanceof Boolean) return Values.num(value);
        if (value instanceof CharSequence s) {
            String text = s.toString();
            try { return Double.parseDouble(text); }
            catch (NumberFormatException ignored) { return text; }
        }
        return value.toString();
    }

    /** Declares a local stored field eligible for equality indexing; stores may ignore it. */
    default void indexField(String model, String field) {}

    /**
     * Returns a superset of ids whose stored {@code field} matches the canonical
     * {@code value} (see {@link #indexKey}), or {@code null} if the field is not indexed.
     * Callers must still evaluate the full domain against returned candidates.
     */
    default Set<Integer> indexLookup(String model, String field, Object value) { return null; }
    void put(String model, int id, Map<String, Object> data);
    int nextId(String model);
    List<Integer> ids(String model);
    void delete(String model, int id);
}
