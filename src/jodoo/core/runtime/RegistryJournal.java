package jodoo.core.runtime;

import jodoo.core.meta.ModelDef;
import jodoo.core.runtime.Store;
import jodoo.core.meta.DeclarativeModelDefCodec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Append-only, Store-backed changelog of declarative {@link ModelDef} snapshots.
 * All worker nodes sharing one {@code Store} read the same journal and converge on
 * the same global {@code generation}. This class is pure infrastructure: it writes
 * the journal namespace directly through {@link Store}, never through {@code Env},
 * and carries no in-memory generation state.
 *
 * <p>Snapshots contain declarative metadata only; Java method layers are node-local
 * and must be provided by each node's {@code baseDefs}. Atomicity is per {@code Store}
 * operation (and per journal instance within a JVM); see the documented boundaries.</p>
 */
public final class RegistryJournal {
    public static final String MODEL = "jodoo.registry_log";

    public record Entry(long generation, String node, long timestamp, List<ModelDef> defs) {}

    private final Store store;

    public RegistryJournal(Store store) {
        if (store == null) throw new IllegalArgumentException("store is required");
        this.store = store;
    }

    /** Highest committed generation in the journal, or 0 when empty. */
    public synchronized long head() {
        long max = 0;
        for (int id : store.ids(MODEL)) {
            Map<String, Object> row = store.get(MODEL, id);
            Long gen = longOf(row == null ? null : row.get("generation"));
            if (gen != null && gen > max) max = gen;
        }
        return max;
    }

    /** Reads one committed entry; returns null when the generation is absent. */
    public synchronized Entry entry(long generation) {
        for (int id : store.ids(MODEL)) {
            Map<String, Object> row = store.get(MODEL, id);
            if (row == null) continue;
            Long gen = longOf(row.get("generation"));
            if (gen != null && gen == generation) return decode(row, gen);
        }
        return null;
    }

    /** All entries with generation strictly greater than {@code after}, in ascending order. */
    public synchronized List<Entry> entriesAfter(long after) {
        List<Entry> out = new ArrayList<>();
        List<long[]> keys = new ArrayList<>();
        for (int id : store.ids(MODEL)) {
            Map<String, Object> row = store.get(MODEL, id);
            Long gen = row == null ? null : longOf(row.get("generation"));
            if (gen != null && gen > after) keys.add(new long[]{gen, id});
        }
        keys.sort(Comparator.comparingLong(a -> a[0]));
        for (long[] key : keys) {
            Map<String, Object> row = store.get(MODEL, (int) key[1]);
            if (row == null) continue;
            out.add(decode(row, key[0]));
        }
        return List.copyOf(out);
    }

    /**
     * Appends one snapshot at {@code max(head, minGeneration - 1) + 1}, so local
     * generations never move backwards. Returns the allocated global generation.
     */
    public synchronized long publish(String node, List<ModelDef> defs, long minGeneration) {
        if (node == null || node.isBlank()) throw new IllegalArgumentException("node is required");
        String encoded = DeclarativeModelDefCodec.encode(defs);
        long next = Math.max(head(), minGeneration - 1) + 1;
        if (next > Integer.MAX_VALUE)
            throw new IllegalStateException("registry journal generation overflow");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("generation", next);
        row.put("node", node);
        row.put("timestamp", System.currentTimeMillis());
        row.put("defs", encoded);
        store.put(MODEL, (int) next, row);
        return next;
    }

    public long publish(String node, List<ModelDef> defs) {
        return publish(node, defs, 1);
    }

    private static Entry decode(Map<String, Object> row, long generation) {
        Object raw = row.get("defs");
        if (!(raw instanceof String json))
            throw new IllegalArgumentException("corrupt registry journal entry at generation " + generation);
        List<ModelDef> defs = DeclarativeModelDefCodec.decode(json);
        return new Entry(generation, str(row.get("node")),
                longOf(row.get("timestamp")) == null ? 0L : longOf(row.get("timestamp")), defs);
    }

    private static Long longOf(Object o) {
        if (o instanceof Number n) return n.longValue();
        return null;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
