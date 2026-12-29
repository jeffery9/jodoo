package jodoo.core.store;

import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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

    /**
     * Loads all rows of a model in a single query, or returns {@code null} when
     * unsupported. Returned rows follow the same snapshot rules as {@link #getAll}.
     */
    default Map<Integer, Map<String, Object>> getAllOfModel(String model) { return null; }

    /** Reads a single field without requiring callers to materialise the whole row. */
    default Object getField(String model, int id, String field) {
        Map<String, Object> row = get(model, id);
        return row == null ? null : row.get(field);
    }

    /** Whether rows returned by this store are immutable and safe to retain in undo logs. */
    default boolean immutableRows() { return false; }

    /** Whether the store tracks monotonic row revisions for optimistic writes. */
    default boolean optimisticWrites() { return false; }

    /** Current row revision, or 0 when the row is absent or revisions are unsupported. */
    default long revision(String model, int id) { return 0L; }

    /** Batch revision lookup for transaction-start snapshots; absent ids are omitted. */
    default Map<Integer, Long> revisions(String model, Collection<Integer> ids) {
        Map<Integer, Long> out = new LinkedHashMap<>();
        if (ids == null) return out;
        for (int id : ids) {
            long rev = revision(model, id);
            if (rev > 0) out.put(id, rev);
        }
        return out;
    }

    /** Maximum number of rows a single {@link #lockIds} call may lock. */
    int MAX_LOCK_IDS = 1000;

    /**
     * Maximum number of relation hops traversed by a dotted domain path or
     * dotted order term. Deeper paths fail explicitly instead of pushing
     * unbounded correlated subqueries or recursive metadata traversal.
     */
    int MAX_DOT_HOPS = 16;

    /**
     * Whether the store captures row revisions at transaction start for
     * long-running optimistic transactions.
     */
    default boolean transactionSnapshots() { return false; }

    /**
     * Locks the given rows inside the active {@link Tx} using PostgreSQL
     * {@code SELECT ... FOR UPDATE} and returns the revisions observed while
     * holding the locks. Returns {@code null} when the backend does not support
     * targeted row locking. With {@code nowait}, a row held by another
     * transaction fails fast instead of waiting.
     */
    default Map<Integer, Long> lockIds(String model, Collection<Integer> ids, boolean nowait)
            throws Exception {
        return null;
    }

    /**
     * Atomically writes {@code row} only when the current row revision equals
     * {@code expected} (0 means the row must be absent). Returns the new positive
     * revision, or {@code -1} when another writer changed the row concurrently.
     */
    default long putIfRevision(String model, int id, long expected, Map<String, Object> row) {
        put(model, id, row);
        return 1L;
    }

    /** Sentinel canonical key for a missing or null field value. */
    Object NULL_KEY = new Object() {
        @Override public String toString() { return "NULL"; }
    };

    /**
     * Canonical key for equality indexes. Numeric equality follows domain comparison
     * (numbers, booleans and numeric strings collapse to one value) so an index lookup
     * never misses a row that an equality domain would match.
     */
    static Object indexKey(Object value) {
        if (value == null) return NULL_KEY;
        if (value instanceof Number || value instanceof Boolean) return num(value);
        if (value instanceof CharSequence s) {
            String text = s.toString();
            try { return Double.parseDouble(text); }
            catch (NumberFormatException ignored) { return text; }
        }
        return value.toString();
    }

    private static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        return 0;
    }

    /**
     * Returns true when another row of {@code model} already stores the exact
     * non-null scalar values of {@code key} (all fields must match). The default
     * scans the model rows; SQL stores may query the active transaction directly.
     */
    default boolean uniqueConflict(String model, Map<String, Object> key, int excludeId) {
        for (int id : ids(model)) {
            if (id == excludeId) continue;
            Map<String, Object> row = get(model, id);
            if (row == null) continue;
            boolean match = true;
            for (Map.Entry<String, Object> e : key.entrySet()) {
                if (!sameUniqueValue(row.get(e.getKey()), e.getValue())) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
        return false;
    }

    /** Exact scalar equality for unique keys (numbers compare numerically). */
    static boolean sameUniqueValue(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof Number na && b instanceof Number nb)
            return Double.compare(na.doubleValue(), nb.doubleValue()) == 0;
        return a.equals(b);
    }

    /** A store-held serialization lock for one unique constraint, released by {@link #close()}. */
    interface UniqueLock extends AutoCloseable {
        @Override void close();
    }

    /**
     * Serializes concurrent writers on one model unique constraint until the
     * returned lock is closed or, for SQL stores, the active transaction ends.
     */
    default UniqueLock lockUnique(String model, String constraint) { return () -> {}; }

    /** Declares a local stored field eligible for equality indexing; stores may ignore it. */
    default void indexField(String model, String field) {}

    /**
     * Returns a superset of ids whose stored {@code field} matches the canonical
     * {@code value} (see {@link #indexKey}), or {@code null} if the field is not indexed.
     * Callers must still evaluate the full domain against returned candidates.
     */
    default Set<Integer> indexLookup(String model, String field, Object value) { return null; }

    /**
     * Returns a superset of ids whose indexed {@code field} matches any of the given
     * canonical keys, or {@code null} if any key is not indexed. Stores with batched
     * query support override this to avoid one query per key in cascade checks.
     */
    default Set<Integer> indexLookupAny(String model, String field, Collection<Object> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<Integer> out = new LinkedHashSet<>();
        for (Object v : values) {
            Set<Integer> found = indexLookup(model, field, v);
            if (found == null) return null;
            out.addAll(found);
        }
        return out;
    }

    /** One conjunct leaf of a prefix domain, safe for parameterised candidate pushdown. */
    record Leaf(String field, String op, Object expected, boolean exact,
                List<String> path, List<String> comodels) {
        public Leaf(String field, String op, Object expected) {
            this(field, op, expected, true, List.of(), List.of());
        }
        public Leaf(String field, String op, Object expected, boolean exact) {
            this(field, op, expected, exact, List.of(), List.of());
        }
        public boolean local() { return path.isEmpty(); }
    }

    /**
     * Top-level AND conjuncts extracted from a prefix domain. When {@code exact} is
     * true every term of the domain was converted, so the conjuncts are equivalent
     * to the domain; otherwise skipped OR/NOT or unsupported leaves make this a
     * superset of the domain matches. Callers always apply the exact domain afterwards.
     */
    /**
     * Candidate query specification: a disjunction of AND branches (DNF).
     * An empty conjunct list means TRUE (widening branch); {@code exact=false}
     * forbids pushing LIMIT/OFFSET even when SQL predicates are emitted.
     */
    record CandidateSpec(List<Leaf> conjuncts, boolean exact, List<List<Leaf>> orBranches) {
        public CandidateSpec(List<Leaf> conjuncts, boolean exact) { this(conjuncts, exact, null); }

        public List<List<Leaf>> branches() {
            return orBranches == null ? List.of(conjuncts) : orBranches;
        }
    }

    /**
     * One ORDER BY term for candidate pushdown; {@code numeric} selects JSONB numeric
     * coercion. A non-empty {@code path} orders by a stored {@code many2one} expression
     * via correlated subqueries with bound hop comodels and field names.
     */
    record OrderBy(String field, boolean desc, boolean numeric,
                   List<String> path, List<String> comodels) {
        public OrderBy(String field, boolean desc, boolean numeric) {
            this(field, desc, numeric, List.of(), List.of());
        }
    }

    /**
     * Optional parameterised candidate-id pushdown over a single query instead of
     * loading the whole model. Returns ids in ascending order unless {@code order}
     * is applied, or {@code null} when the store cannot push the spec down.
     * {@code limit}/{@code offset} are supplied only when applying them to the
     * candidate set cannot drop a domain or record-rule match.
     */
    default List<Integer> candidateIds(String model, CandidateSpec spec,
                                       List<OrderBy> order, Integer limit, Integer offset) {
        return null;
    }

    /**
     * Optional parameterised SQL count for an exact candidate specification.
     * Returns {@code null} when the store must evaluate candidates in Java.
     */
    default Integer countCandidates(String model, CandidateSpec spec) { return null; }

    /**
     * One aggregated group returned by {@link #groupCandidates}: JSON-decoded
     * group keys in request order, the smallest matching id in the group (used
     * to preserve ascending-id group order), the matching row count and each
     * requested {@code "field:op"} aggregate value in raw SQL numeric form.
     */
    record GroupRow(List<Object> keys, int firstId, int count, Map<String, Object> aggregates) {}

    /**
     * Optional parameterised SQL GROUP BY pushdown for {@code read_group} over
     * an exact candidate specification. {@code groupFields} are validated local
     * stored scalar field names and {@code aggregates} are validated
     * {@code "field:op"} specs with op in count/sum/avg/min/max. Returns
     * {@code null} when the store cannot push the request down, so callers fall
     * back to candidate evaluation. Group keys merge missing and JSON null
     * values into one null key, and ordering follows {@code firstId}.
     */
    default List<GroupRow> groupCandidates(String model, CandidateSpec spec,
                                           List<String> groupFields,
                                           List<String> aggregates) { return null; }

    /**
     * Optional database transaction attached to an {@code Env} transaction boundary.
     * While open, all {@code Store} operations issued by the owning thread share one
     * connection; {@link #commit()} makes them durable and {@link #close()} rolls them
     * back and releases the connection. Stores that do not support database
     * transactions return {@code null} and rely on {@code Env}'s undo log alone.
     */
    interface Tx extends AutoCloseable {
        void commit() throws Exception;
        @Override void close() throws Exception;
    }

    /**
     * Locks up to {@code limit} rows of {@code model} inside the active transaction
     * with {@code FOR NO KEY UPDATE SKIP LOCKED}, returning their {@code id} and
     * {@code data} columns. Returns {@code null} when the backend does not support
     * row-level locking.
     */
    default List<Map<String, Object>> lockRows(String model, int limit) throws Exception {
        return null;
    }

    /**
     * Opens a transaction for the current {@code Env} transaction boundary,
     * or returns {@code null} when the store has no database transaction support.
     */
    default Tx openTransaction() { return null; }

    /**
     * Opens a {@link Cursor} for addon-level SQL, bound to the active transaction
     * when one exists. Returns {@code null} for stores without SQL support.
     */
    default Cursor cursor() throws SQLException { return null; }

    /** Atomically allocates the next id and inserts {@code row}, returning the new id. */
    default int insertNew(String model, Map<String, Object> row) {
        int id = nextId(model);
        row.put("id", id);
        put(model, id, row);
        return id;
    }

    /** Batch delete returning the deleted row snapshots so {@code Env} can undo them. */
    default Map<Integer, Map<String, Object>> deleteAll(String model, Collection<Integer> ids) {
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) {
            Map<String, Object> old = get(model, id);
            delete(model, id);
            if (old != null) out.put(id, old);
        }
        return out;
    }

    /** Batch delete without returning snapshots, for autocommit unlinks. */
    default void deleteBatch(String model, Collection<Integer> ids) {
        for (int id : ids) delete(model, id);
    }

    /** Conditional batch write; returns the new revision per id, or -1 on conflict. */
    default Map<Integer, Long> putAllIfRevision(String model, Map<Integer, Long> expected,
                                                Map<Integer, Map<String, Object>> rows) {
        Map<Integer, Long> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, Object>> e : rows.entrySet())
            out.put(e.getKey(), putIfRevision(model, e.getKey(),
                    expected.getOrDefault(e.getKey(), 0L), e.getValue()));
        return out;
    }

    void put(String model, int id, Map<String, Object> data);
    int nextId(String model);

    /**
     * Atomically allocates a numbered block from a named sequence, returning the
     * first number of the block. Like PostgreSQL sequences, allocation is
     * non-transactional: rolled-back work may leave a gap, never a duplicate.
     */
    default long nextSequence(String name, int increment) {
        throw new UnsupportedOperationException(
                "named sequences are not supported by " + getClass().getSimpleName());
    }
    List<Integer> ids(String model);
    void delete(String model, int id);
}
