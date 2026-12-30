package jodoo.core.orm;

import jodoo.core.meta.BootstrapLedger;
import jodoo.core.meta.CallContext;
import jodoo.core.meta.Constraint;
import jodoo.core.orm.CrudMethods;
import jodoo.core.expr.Domain;
import jodoo.core.expr.Expr;
import jodoo.core.expr.Principal;
import jodoo.core.expr.Reader;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.meta.OnDelete;
import jodoo.core.meta.Registry;
import jodoo.core.meta.SqlConstraintDef;
import jodoo.core.res.CompanyService;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Cursor;
import jodoo.core.store.Store;
import jodoo.core.expr.Values;
import jodoo.core.geo.GeoGeometry;
import jodoo.core.geo.SpatialIndex;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runtime environment pinned to one Registry generation. All writes queue
 * dependency triggers and constraints; flush() settles computes in rank order.
 */
public final class Env implements Reader, Principal, CallContext {
    /** Odoo SUPERUSER_ID: bypasses all model, field and record access controls. */
    public static final int SUPERUSER_ID = CallContext.SUPERUSER_ID;

    /** Odoo-style non-interactive public user for {@code auth='public'} addon routes. */
    public static final int PUBLIC_UID = 4;

    public final Registry reg;
    public final Store store;
    public final int uid;
    /** Optional access control hook; null means no ACL enforcement (root/internal). */
    public final AccessControl acl;
    /** Immutable Odoo-style execution context shared across views. */
    private final Map<String, Object> context;
    /** Read-only view flag: writes, creates, unlinks and non-read SQL fail explicitly. */
    private final boolean readOnly;

    private static final class ComputeFrame {
        final String model;
        final String field;
        final Set<Integer> ids;
        final Map<Integer, Object> staged = new HashMap<>();

        ComputeFrame(String model, String field, Collection<Integer> ids) {
            this.model = model;
            this.field = field;
            this.ids = new HashSet<>(ids);
        }
    }

    /** Shared transaction and compute state across withUser/withAcl/sudo views. */
    private static final class State {
        /** ACL of the owning Env; a sudo view switching back to a user must restore it. */
        AccessControl ownerAcl;
        final Map<Registry.FieldKey, Set<Integer>> todo = new LinkedHashMap<>();
        final Map<String, Set<Integer>> checks = new LinkedHashMap<>();
        final Map<Registry.FieldKey, Expr.Node> compiled = new HashMap<>();
        /** Rows loaded by a batch prefetch; invalidated on every Env write or rollback. */
        final Map<String, Map<Integer, Map<String, Object>>> rows = new HashMap<>();
        String lastModel;
        Map<Integer, Map<String, Object>> lastTable;
        final List<Runnable> undo = new ArrayList<>();
        /** Undo-log size at each nested begin, so a failed inner operation rolls back only itself. */
        final List<Integer> undoMarks = new ArrayList<>();
        /** Optional store-level transaction bound to this undo-log boundary. */
        Store.Tx tx;
        int txDepth = 0;
        int batchDepth = 0;
        /** Row revisions captured at first read or explicit lock inside this transaction. */
        final Map<String, Map<Integer, Long>> expected = new HashMap<>();
        /** Row keys already pinned by FOR UPDATE inside this transaction. */
        final Set<String> locked = new HashSet<>();
        /** Unique-constraint locks held until the outermost transaction ends. */
        final List<Store.UniqueLock> uniqueLocks = new ArrayList<>();
        final Set<String> lockedUnique = new HashSet<>();
        /** Stack of active Java compute evaluations (top of stack receives self-assignments). */
        final Deque<ComputeFrame> computeFrames = new ArrayDeque<>();
        /** Depth of active CRUD read override chains per model (re-entrancy guard). */
        final Map<String, Integer> readOverrideDepth = new HashMap<>();
        /** Computed fields currently running an inverse method (recursive write guard). */
        final Set<String> inverseActive = new HashSet<>();
        /** Active create/write/unlink effect recorder, or null when recording is off. */
        WriteRecorder writeRecorder;

        State(AccessControl ownerAcl) { this.ownerAcl = ownerAcl; }

        void clearTransactionState() {
            expected.clear();
            locked.clear();
        }

        Long expectedRevision(String model, int id) {
            Map<Integer, Long> table = expected.get(model);
            return table == null ? null : table.get(id);
        }

        void snapshot(String model, int id, long rev) {
            expected.computeIfAbsent(model, k -> new HashMap<>()).putIfAbsent(id, rev);
        }

        void confirm(String model, int id, long rev) {
            expected.computeIfAbsent(model, k -> new HashMap<>()).put(id, rev);
        }

        void beginBatch() { batchDepth++; }

        void endBatch() {
            if (--batchDepth == 0) {
                rows.clear();
                lastModel = null;
                lastTable = null;
            }
        }

        boolean has(String model, int id) {
            Map<Integer, Map<String, Object>> table = rows.get(model);
            return table != null && table.containsKey(id);
        }

        Map<String, Object> cached(String model, int id) {
            Map<Integer, Map<String, Object>> table =
                    model == lastModel || model.equals(lastModel) ? lastTable : rows.get(model);
            return table == null ? null : table.get(id);
        }

        void cache(String model, Map<Integer, Map<String, Object>> loaded) {
            if (loaded.isEmpty()) return;
            Map<Integer, Map<String, Object>> table = rows.get(model);
            if (table == null) {
                table = new LinkedHashMap<>(loaded);
                rows.put(model, table);
            } else table.putAll(loaded);
            lastModel = model;
            lastTable = table;
        }

        void cache(String model, int id, Map<String, Object> row) {
            cache(model, Map.of(id, row));
        }

        void forget(String model, int id) {
            Map<Integer, Map<String, Object>> table = rows.get(model);
            if (table != null) table.remove(id);
        }
    }

    private final State state;

    /** True when a record row still exists in the store or this transaction's cache. */
    public boolean recordExists(String model, int id) {
        if (id <= 0 || model == null || reg.model(model) == null) return false;
        return state.cached(model, id) != null || store.get(model, id) != null;
    }

    /** Starts a compute frame so Java compute methods can assign the computed field via set(). */
    private ComputeFrame beginCompute(String model, String field, Collection<Integer> ids) {
        ComputeFrame frame = new ComputeFrame(model, field, ids);
        state.computeFrames.push(frame);
        return frame;
    }

    private void endCompute(ComputeFrame frame) {
        if (state.computeFrames.peek() == frame) state.computeFrames.pop();
        else state.computeFrames.remove(frame);
    }

    /** Captures a self-assignment made inside an active Java compute method. */
    boolean stageCompute(String model, Collection<Integer> ids, String field, Object value) {
        ComputeFrame frame = state.computeFrames.peek();
        if (frame == null || !frame.model.equals(model) || !frame.field.equals(field)) return false;
        boolean staged = false;
        for (int id : ids) {
            if (frame.ids.contains(id)) {
                frame.staged.put(id, value);
                staged = true;
            }
        }
        return staged;
    }

    /** True while a CRUD {@code read} override is executing for {@code model}. */
    boolean readOverrideActive(String model) {
        Integer depth = state.readOverrideDepth.get(model);
        return depth != null && depth > 0;
    }

    private void beginReadOverride(String model) {
        state.readOverrideDepth.merge(model, 1, Integer::sum);
    }

    private void endReadOverride(String model) {
        Integer depth = state.readOverrideDepth.get(model);
        if (depth == null || depth <= 1) state.readOverrideDepth.remove(model);
        else state.readOverrideDepth.put(model, depth - 1);
    }

    /** Loads a batch of rows through Store.getAll for reuse by domain evaluation and reads. */
    public void prefetch(String model, Collection<Integer> ids) {
        if (ids == null || ids.isEmpty()) return;
        List<Integer> missing = new ArrayList<>();
        for (int id : ids) if (!state.has(model, id)) missing.add(id);
        if (!missing.isEmpty()) {
            Map<Integer, Map<String, Object>> loaded = store.getAll(model, missing);
            state.cache(model, loaded);
            if (state.txDepth > 0 && store.transactionSnapshots()) {
                List<Integer> present = new ArrayList<>();
                for (Map.Entry<Integer, Map<String, Object>> e : loaded.entrySet())
                    if (e.getValue() != null) present.add(e.getKey());
                if (!present.isEmpty())
                    for (Map.Entry<Integer, Long> e : store.revisions(model, present).entrySet())
                        state.snapshot(model, e.getKey(), e.getValue());
            }
        }
    }

    /**
     * Pins rows with PostgreSQL {@code SELECT ... FOR UPDATE} inside this Env's
     * transaction before a long-running read-modify-write sequence. Revisions
     * observed under the locks become the transaction's expected write revisions.
     */
    public void lockRows(String model, Collection<Integer> ids) { lockRows(model, ids, false); }

    /** Non-blocking variant that throws on rows already locked by another transaction. */
    public void lockRows(String model, Collection<Integer> ids, boolean nowait) {
        if (ids == null || ids.isEmpty()) return;
        if (ids.size() > Store.MAX_LOCK_IDS)
            throw new IllegalArgumentException("too many rows to lock: " + ids.size());
        if (state.txDepth == 0) begin();
        List<Integer> target = new ArrayList<>();
        for (int id : ids) if (id > 0 && state.locked.add(model + "#" + id)) target.add(id);
        if (target.isEmpty()) return;
        Map<Integer, Long> locked = null;
        try {
            locked = store.lockIds(model, target, nowait);
        } catch (Exception e) {
            throw new IllegalStateException("lockIds " + model, e);
        } finally {
            if (locked == null) for (int id : target) state.locked.remove(model + "#" + id);
        }
        if (locked != null && !locked.isEmpty())
            for (Map.Entry<Integer, Long> e : locked.entrySet())
                state.snapshot(model, e.getKey(), e.getValue());
    }

    private long expectedRevision(String model, int id) {
        Long expected = state.expectedRevision(model, id);
        return expected != null ? expected
                : (store.optimisticWrites() ? store.revision(model, id) : 0L);
    }

    private void put(String model, int id, Map<String, Object> row) {
        putWithOld(model, id, row, store.get(model, id));
    }

    /**
     * In-row symmetric synchronisation for {@code MANY2MANY} fields that declare an
     * explicit {@code inverse} on a comodel field pointing back to this model. Writes
     * go through {@link #put} so the undo log restores both sides on rollback.
     */
    private void syncMany2ManyInverse(String model, int id, FieldDef f,
                                      List<Integer> oldTargets, List<Integer> newTargets) {
        if (f.inverse == null || f.comodel == null) return;
        Model comodelDef = reg.model(f.comodel);
        if (comodelDef == null || comodelDef.abstractModel) return;
        FieldDef inv = comodelDef.fields.get(f.inverse);
        if (inv == null || inv.type != FieldType.MANY2MANY || !model.equals(inv.comodel)) return;
        Set<Integer> prev = new LinkedHashSet<>(oldTargets);
        Set<Integer> next = new LinkedHashSet<>(newTargets);
        for (int target : next)
            if (!prev.contains(target)) adjustMany2ManyInverse(f.comodel, target, inv.name, id, true);
        for (int target : prev)
            if (!next.contains(target)) adjustMany2ManyInverse(f.comodel, target, inv.name, id, false);
    }

    private void adjustMany2ManyInverse(String model, int id, String field, int peer, boolean add) {
        Map<String, Object> row = store.get(model, id);
        if (row == null) return;
        List<Integer> vals = new ArrayList<>(Values.idsOf(row.get(field)));
        if (add ? vals.contains(peer) : !vals.contains(peer)) return;
        if (add) vals.add(peer);
        else vals.remove(Integer.valueOf(peer));
        vals.sort(Integer::compareTo);
        Map<String, Object> updated = new LinkedHashMap<>(row);
        updated.put(field, vals);
        recordWrite(model, "write", List.of(id), Set.of(field));
        put(model, id, updated);
        queueTriggers(model, Set.of(field), List.of(id));
    }
    private Map<String, Object> undoSnapshot(Map<String, Object> old) {
        if (old == null || store.immutableRows()) return old;
        return new LinkedHashMap<>(old);
    }

    private void putWithOld(String model, int id, Map<String, Object> row, Map<String, Object> old) {
        if (state.txDepth == 0) begin();
        if (old != null) lockRows(model, List.of(id));
        // Snapshot the old row unless the store already publishes immutable views.
        Map<String, Object> snapshot = undoSnapshot(old);
        SpatialIndex index = SpatialIndex.of(store, reg);
        state.undo.add(() -> index.restore(model, id, snapshot));
        state.undo.add(() -> {
            if (snapshot == null) store.delete(model, id);
            else store.put(model, id, snapshot);
        });
        long expected = old == null ? 0L : expectedRevision(model, id);
        long rev = store.putIfRevision(model, id, expected, row);
        if (rev < 0)
            throw new IllegalStateException(model + "#" + id + ": concurrent write conflict");
        state.confirm(model, id, rev);
        index.update(model, id, row);
        state.forget(model, id);
    }

    /** In-row translation for a translatable field, keyed by field + "__trans" JSON map. */
    Object inlineTranslation(String model, int id, String field, String lang) {
        prefetch(model, List.of(id));
        Map<String, Object> row = state.cached(model, id);
        if (row == null) return null;
        Object map = row.get(field + "__trans");
        if (map instanceof Map<?, ?> m) return m.get(lang);
        return null;
    }

    /** Stores a translated value inline on the record row, participating in undo/commit. */
    void writeTranslation(String model, int id, String field, Object value) throws Exception {
        String lang = I18nService.activeLang(this);
        if (I18nService.isEnglish(lang) || value == null) return;
        String key = field + "__trans";
        Map<String, Object> old = store.get(model, id);
        if (old == null) return;
        Map<String, Object> row = new LinkedHashMap<>(old);
        Map<String, Object> trans = new LinkedHashMap<>();
        if (old.get(key) instanceof Map<?, ?> m)
            for (Map.Entry<?, ?> e : m.entrySet()) trans.put(String.valueOf(e.getKey()), e.getValue());
        trans.put(lang, String.valueOf(value));
        row.put(key, trans);
        put(model, id, row);
    }

    private void delete(String model, int id) {
        Map<String, Object> snapshot = undoSnapshot(store.get(model, id));
        SpatialIndex index = SpatialIndex.of(store, reg);
        state.undo.add(() -> index.restore(model, id, snapshot));
        state.undo.add(() -> {
            if (snapshot != null) store.put(model, id, snapshot);
        });
        store.delete(model, id);
        index.remove(model, id, null);
        state.forget(model, id);
    }

    private void begin() {
        if (state.txDepth++ == 0) {
            state.undo.clear();
            state.undoMarks.clear();
            state.clearTransactionState();
            state.tx = store.openTransaction();
        }
        state.undoMarks.add(state.undo.size());
    }

    private void commit() {
        if (state.txDepth == 0) return;
        if (--state.txDepth == 0) {
            Store.Tx tx = state.tx;
            state.tx = null;
            state.undo.clear();
            state.undoMarks.clear();
            state.clearTransactionState();
            if (tx != null) {
                try { tx.commit(); }
                catch (Exception e) { throw new IllegalStateException("commit store transaction", e); }
                finally { releaseUniqueLocks(); }
            } else {
                releaseUniqueLocks();
            }
        } else if (!state.undoMarks.isEmpty()) {
            state.undoMarks.remove(state.undoMarks.size() - 1);
        }
    }

    private void abort() {
        if (state.txDepth == 0) return;
        if (--state.txDepth == 0) { rollback(); return; }
        if (state.undoMarks.isEmpty()) return;
        int mark = state.undoMarks.remove(state.undoMarks.size() - 1);
        for (int i = state.undo.size() - 1; i >= mark; i--) state.undo.get(i).run();
        state.undo.subList(mark, state.undo.size()).clear();
        state.todo.clear();
        state.checks.clear();
        state.rows.clear();
    }

    private void rollback() {
        state.txDepth = 0;
        state.undoMarks.clear();
        Store.Tx tx = state.tx;
        state.tx = null;
        state.clearTransactionState();
        Exception closeFailure = null;
        if (tx != null) {
            try { tx.close(); }
            catch (Exception e) { closeFailure = e; }
        }
        for (int i = state.undo.size() - 1; i >= 0; i--) state.undo.get(i).run();
        state.undo.clear();
        state.todo.clear();
        state.checks.clear();
        state.rows.clear();
        releaseUniqueLocks();
        if (closeFailure != null)
            throw new IllegalStateException("rollback store transaction", closeFailure);
    }

    private void releaseUniqueLocks() {
        for (int i = state.uniqueLocks.size() - 1; i >= 0; i--) {
            try { state.uniqueLocks.get(i).close(); } catch (Exception ignored) { }
        }
        state.uniqueLocks.clear();
        state.lockedUnique.clear();
    }

    public Env(Registry reg, Store store) { this(reg, store, SUPERUSER_ID, null); }
    public Env(Registry reg, Store store, int uid) { this(reg, store, uid, null); }
    public Env(Registry reg, Store store, int uid, AccessControl acl) {
        this(reg, store, uid, acl, new State(acl));
    }
    private Env(Registry reg, Store store, int uid, AccessControl acl, State state) {
        this(reg, store, uid, acl, state, Map.of());
    }
    private Env(Registry reg, Store store, int uid, AccessControl acl, State state,
                Map<String, Object> context) {
        this(reg, store, uid, acl, state, context, false);
    }
    private Env(Registry reg, Store store, int uid, AccessControl acl, State state,
                Map<String, Object> context, boolean readOnly) {
        this.reg = reg;
        this.store = store;
        this.uid = uid;
        this.acl = acl;
        this.state = state;
        this.context = context;
        this.readOnly = readOnly;
    }

    /** Internal detached Env over an overlay store (used by onchange evaluation). */
    static Env overlay(Registry reg, Store store, int uid, AccessControl acl,
                       Map<String, Object> context) {
        Map<String, Object> ctx = context == null ? Map.of() : Map.copyOf(context);
        return new Env(reg, store, uid, acl, new State(acl), ctx);
    }

    /**
     * Returns a view of this environment running as another user, sharing the transaction state.
     * Switching back from a sudo view to a non-superuser restores the owning ACL so that
     * {@code sudo().withUser(uid)} can never silently drop access control.
     */
    public Env withUser(int uid) {
        AccessControl effective = uid != SUPERUSER_ID && acl == null ? state.ownerAcl : acl;
        return new Env(reg, store, uid, effective, state, context, readOnly);
    }
    /** Returns a view of this environment with access control attached or replaced. */
    public Env withAcl(AccessControl acl) {
        if (acl != null && state.ownerAcl == null) state.ownerAcl = acl;
        return new Env(reg, store, uid, acl, state, context, readOnly);
    }
    /** Returns a superuser view bypassing all ACLs while sharing the transaction state (Odoo sudo()). */
    public Env sudo() { return new Env(reg, store, SUPERUSER_ID, null, state, context, readOnly); }
    /** Returns a read-only view sharing transaction state; mutations fail explicitly. */
    public Env readOnly() {
        return readOnly ? this : new Env(reg, store, uid, acl, state, context, true);
    }
    /** True when this environment rejects record writes, creates, unlinks and non-read SQL. */
    public boolean isReadOnly() { return readOnly; }
    private void checkWritable(String operation) {
        if (readOnly) throw new IllegalStateException("read-only call cannot " + operation);
    }
    /** Returns a view with an Odoo-style context (active_test, default_*, ...), sharing state. */
    public Env withContext(Map<String, Object> values) {
        Map<String, Object> merged = new LinkedHashMap<>(context);
        if (values != null) merged.putAll(values);
        Env view = new Env(reg, store, uid, acl, state, Map.copyOf(merged), readOnly);
        if (view.context.containsKey("allowed_company_ids") && reg.model(ResDefs.RES_USERS) != null)
            CompanyService.allowedCompanyIds(view);
        return view;
    }

    @Override public Map<String, Object> context() { return context; }

    /** Public transaction boundary for atomic multi-operation callers and dry runs. */
    public void beginTransaction() { begin(); }
    public void commitTransaction() throws Exception { commit(); }
    public void rollbackTransaction() { rollback(); }
    /** Validates one create, write or unlink effect before the ORM applies it. */
    @FunctionalInterface
    public interface WriteGuard {
        void check(String model, String operation, Collection<Integer> ids, Set<String> fields);
    }

    /**
     * Installs a write guard on the shared transaction state until closed;
     * closing restores any enclosing guard. Used by callers that must validate
     * the side effects of invoked business code.
     */
    public static final class WriteRecorder implements AutoCloseable {
        private final State state;
        private final WriteRecorder previous;
        private final WriteGuard guard;
        private boolean closed;

        private WriteRecorder(State state, WriteRecorder previous, WriteGuard guard) {
            this.state = state;
            this.previous = previous;
            this.guard = guard;
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            if (state.writeRecorder == this) state.writeRecorder = previous;
        }
    }

    /** Starts validating create, write and unlink effects on this transaction state. */
    public WriteRecorder recordWrites(WriteGuard guard) {
        if (guard == null) throw new IllegalArgumentException("write guard is required");
        WriteRecorder recorder = new WriteRecorder(state, state.writeRecorder, guard);
        state.writeRecorder = recorder;
        return recorder;
    }

    private void recordWrite(String model, String operation, Collection<Integer> ids,
                             Set<String> fields) {
        WriteRecorder recorder = state.writeRecorder;
        if (recorder == null || recorder.closed) return;
        recorder.guard.check(model, operation, ids == null ? List.of() : ids,
                fields == null ? Set.of() : fields);
    }

    /** True when this Env has an open undo-log transaction that a rollback could discard. */
    public boolean transactionActive() { return state.txDepth > 0; }

    /** Odoo-style SQL cursor sharing this Env's transaction when one is active. */
    @Override public Cursor cr() {
        try { return store.cursor(); }
        catch (java.sql.SQLException e) { throw new IllegalStateException("open JDBC cursor", e); }
    }
    @Override public List<Integer> ids(String model) { return store.ids(model); }

    /** Applies context.active_test only when the query did not specify it explicitly. */
    private Query scoped(Query q) {
        Query base = q == null ? Query.of() : q;
        return base.activeTest == null && context.containsKey("active_test")
                ? base.activeTest(Values.bool(context.get("active_test"))) : base;
    }

    /** Applies the model's declared default order when the query has no explicit order. */
    private Query withDefaultOrder(String model, Query q) {
        if (q == null) q = Query.of();
        if (q.order != null) return q;
        Model m = reg.model(model);
        return m != null && m.order != null && !m.order.isBlank() ? q.order(m.order) : q;
    }

    /** Applies context default_<field> values when the create payload omits the field. */
    private Map<String, Object> withDefaultContext(Model model, Map<String, Object> vals) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (vals != null) out.putAll(vals);
        for (Map.Entry<String, Object> e : context.entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("default_")) continue;
            String field = key.substring("default_".length());
            if (model.fields.containsKey(field) && !out.containsKey(field))
                out.put(field, e.getValue());
        }
        if (shouldDefaultCompany(model) && !out.containsKey("company_id")) {
            int company = CompanyService.currentCompany(this);
            if (company > 0) out.put("company_id", company);
        }
        return out;
    }

    /** Odoo company default on company-bound models for non-superusers or explicit allowed_company_ids. */
    private boolean shouldDefaultCompany(Model model) {
        return (uid != SUPERUSER_ID || context.containsKey("allowed_company_ids"))
                && reg.model(ResDefs.RES_COMPANY) != null
                && model.fields.containsKey("company_id")
                && !model.isProxyField("company_id");
    }

    /** Odoo _parent_store: explicit flag, or the legacy parent_path + self parent_id convention. */
    private boolean parentStore(Model m) {
        if (m == null) return false;
        if (m.parentStore) return true;
        String parentField = parentField(m);
        return "parent_id".equals(parentField)
                && m.fields.containsKey("parent_path")
                && m.fields.get("parent_path").type == FieldType.CHAR
                && m.fields.containsKey(parentField)
                && m.fields.get(parentField).type == FieldType.MANY2ONE
                && m.name.equals(m.fields.get(parentField).comodel);
    }

    private static String parentField(Model m) {
        return m == null || m.parentName == null || m.parentName.isBlank()
                ? "parent_id" : m.parentName;
    }

    private String parentPathBase(String model, Object parentRef) {
        List<Integer> ids = Values.idsOf(parentRef);
        if (ids.isEmpty()) return "";
        Map<String, Object> row = state.cached(model, ids.get(0));
        if (row == null) row = store.get(model, ids.get(0));
        if (row == null) return "";
        Object path = row.get("parent_path");
        return path == null || String.valueOf(path).isBlank() ? ids.get(0) + "/" : String.valueOf(path);
    }

    /** Recomputes parent_path for a record and its descendants after a parent move. */
    private void recomputeParentSubtree(String model, int id, String base) {
        Map<String, Object> row = state.cached(model, id);
        if (row == null) row = store.get(model, id);
        if (row == null) return;
        String old = row.get("parent_path") == null ? "" : String.valueOf(row.get("parent_path"));
        String next = base + id + "/";
        if (!next.equals(old)) {
            Map<String, Object> updated = new LinkedHashMap<>(row);
            updated.put("parent_path", next);
            put(model, id, updated);
        }
        if (old.isEmpty() || old.equals(next)) return;
        for (int other : store.ids(model)) {
            if (other == id) continue;
            Map<String, Object> orow = state.cached(model, other);
            if (orow == null) orow = store.get(model, other);
            if (orow == null) continue;
            String opath = orow.get("parent_path") == null ? "" : String.valueOf(orow.get("parent_path"));
            if (!opath.startsWith(old)) continue;
            Map<String, Object> updated = new LinkedHashMap<>(orow);
            updated.put("parent_path", next + opath.substring(old.length()));
            put(model, other, updated);
        }
    }

    private boolean enforced() { return acl != null && uid != SUPERUSER_ID; }
    private void checkModel(String model, String mode) {
        if (enforced()) acl.checkModel(this, model, mode);
    }
    private void checkFields(String model, Collection<String> fields, String mode) {
        if (enforced()) acl.checkFields(this, model, fields, mode);
    }
    private void checkRecords(String model, Collection<Integer> ids, String mode) {
        if (enforced()) acl.checkRecords(this, model, ids, mode);
    }
    private void checkCreate(String model, int id) {
        if (enforced()) acl.checkCreate(this, model, id);
    }
    private void checkDomainFields(String model, List<Object> domain) {
        if (enforced()) acl.checkDomainFields(this, model, domain);
    }
    @Override public List<Object> ruleDomain(String model, String mode) {
        return enforced() ? acl.ruleDomain(this, model, mode) : List.of();
    }

    /**
     * Odoo has_access: true when the record exists and the caller's model ACL and
     * record rules for {@code mode} allow it; superuser views only require existence.
     */
    @Override
    public boolean hasAccess(String model, int id, String mode) {
        if (!List.of("read", "write", "create", "unlink").contains(mode))
            throw new IllegalArgumentException("invalid access mode: " + mode);
        if (!recordExists(model, id)) return false;
        if (!enforced()) return true;
        try {
            acl.checkModel(this, model, mode);
            acl.checkRecords(this, model, List.of(id), mode);
            return true;
        } catch (AccessError e) {
            return false;
        }
    }

    /**
     * Creates an Env after a registry reload: backfills missing field defaults on
     * existing rows (Odoo ir.model.fields semantics) and recomputes all computed fields.
     */
    public static Env bootstrap(Registry reg, Store store) throws Exception {
        return bootstrap(reg, store, SUPERUSER_ID, null);
    }

    /** Bootstraps defaults/computes as root, then returns a view with the requested identity and ACL. */
    public static Env bootstrap(Registry reg, Store store, int uid, AccessControl acl) throws Exception {
        return bootstrap(reg, store, uid, acl, null);
    }

    /**
     * Like {@link #bootstrap(Registry, Store, int, AccessControl)}, with an optional
     * per-manager ledger that skips the full-store default/compute scan once the
     * given generation has already been settled on the given store.
     */
    public static Env bootstrap(Registry reg, Store store, int uid, AccessControl acl,
                                BootstrapLedger ledger) throws Exception {
        if (ledger != null && !ledger.requiresBootstrap(reg, store))
            return uid == SUPERUSER_ID && acl == null ? new Env(reg, store)
                    : new Env(reg, store, uid, acl);
        Env e = new Env(reg, store);
        e.begin();
        try {
            for (Model m : reg.models.values()) {
                if (m.abstractModel) continue; // abstract models have no records
                for (FieldDef f : m.fields.values())
                    if (!m.isProxyField(f.name) && f.store && canIndex(f.type))
                        store.indexField(m.name, f.name);
                List<Integer> ids = store.ids(m.name);
                if (ids.isEmpty()) continue;
                boolean hasDefaults = false;
                for (FieldDef f : m.fields.values())
                    if (!m.isProxyField(f.name) && f.defaultValue != null) { hasDefaults = true; break; }
                Map<Integer, Map<String, Object>> rows = hasDefaults ? store.getAll(m.name, ids) : Map.of();
                for (FieldDef f : m.fields.values()) {
                    if (m.isProxyField(f.name)) continue;
                    if (f.defaultValue != null) {
                        for (int id : ids) {
                            Map<String, Object> row = rows.get(id);
                            if (row != null && !row.containsKey(f.name)) {
                                Map<String, Object> updated = new LinkedHashMap<>(row);
                                updated.put(f.name, Values.coerce(f, f.defaultValue));
                                e.putWithOld(m.name, id, updated, row);
                            }
                        }
                    }
                    if (f.isComputed() && f.store) {
                        e.state.todo.computeIfAbsent(
                                new Registry.FieldKey(m.name, f.name), k -> new LinkedHashSet<>()).addAll(ids);
                    }
                }
            }
            e.flush();
        } catch (Exception ex) {
            e.abort();
            throw ex;
        }
        e.commit();
        if (ledger != null) ledger.markSettled(reg, store);
        return uid == SUPERUSER_ID && acl == null ? e : e.withUser(uid).withAcl(acl);
    }

    /** R36 flat bbox sidecar keys for a GEOMETRY field, used by spatial candidate narrowing. */
    private static void applyGeometrySidecar(Map<String, Object> row, FieldDef f, Object value) {
        if (f == null || f.type != FieldType.GEOMETRY) return;
        String p = f.name + "__";
        row.remove(p + "minx");
        row.remove(p + "miny");
        row.remove(p + "maxx");
        row.remove(p + "maxy");
        if (value == null) return;
        GeoGeometry.Bbox b = GeoGeometry.parse(value, f).bbox();
        row.put(p + "minx", b.minX());
        row.put(p + "miny", b.minY());
        row.put(p + "maxx", b.maxX());
        row.put(p + "maxy", b.maxY());
    }

    /** Local stored scalar fields with compact, hashable equality values. */
    private static boolean canIndex(FieldType t) {
        return switch (t) {
            case CHAR, SELECTION, INTEGER, FLOAT, BOOLEAN, DATE, DATETIME, MANY2ONE, REFERENCE -> true;
            default -> false;
        };
    }

    /** Read-only metadata lookup required by {@link Reader}. */
    @Override public Model model(String name) { return reg.model(name); }

    public Object readRaw(String model, int id, String field) {
        if (state.txDepth > 0 && store.transactionSnapshots()
                && state.expectedRevision(model, id) == null) {
            long rev = store.revision(model, id);
            if (rev > 0) state.snapshot(model, id, rev);
        }
        Map<String, Object> row = state.cached(model, id);
        Object raw = row == null ? store.getField(model, id, field) : row.get(field);
        jodoo.core.meta.Model m = reg.model(model);
        return jodoo.core.security.MaskingService.unprotect(
                m == null ? null : m.fields.get(field), raw);
    }

    /** Batched read of selected fields for several ids, preserving ACL, proxy and compute semantics. */
    public List<Map<String, Object>> read(String model, List<Integer> ids, List<String> fields) {
        Model m = requireConcrete(model);
        List<String> cols = fields == null || fields.isEmpty() ? m.fieldOrder() : fields;
        checkModel(model, "read");
        checkFields(model, cols, "read");
        checkRecords(model, ids, "read");
        state.beginBatch();
        try {
            prefetch(model, ids);
            boolean plain = !enforced();
            if (plain && !I18nService.isEnglish(I18nService.activeLang(this)))
                for (String f : cols) {
                    FieldDef fd = m.fields.get(f);
                    if (I18nService.isTranslatable(fd)) { plain = false; break; }
                }
            if (plain) {
                for (String f : cols) {
                    if (f.equals("id")) continue;
                    FieldDef fd = m.fields.get(f);
                    if (fd == null || m.proxyOf(f) != null || fd.isComputed()
                            || fd.protectMode != null
                            || (fd.inverse != null && fd.comodel != null
                                && (fd.type == FieldType.ONE2MANY || fd.type == FieldType.MANY2MANY))) {
                        plain = false;
                        break;
                    }
                }
            }
            Map<String, Map<Integer, Object>> batchComputed = plain ? Map.of()
                    : precomputeVoidNonStored(m, ids, cols);
            List<Map<String, Object>> out = new ArrayList<>();
            for (int id : ids) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                if (plain) {
                    Map<String, Object> cached = state.cached(model, id);
                    for (String f : cols) if (!f.equals("id"))
                        row.put(f, jodoo.core.security.MaskingService.maskField(
                                this, model, f, cached == null ? null : cached.get(f)));
                } else {
                    for (String f : cols) if (!f.equals("id")) {
                        Map<Integer, Object> batch = batchComputed.get(f);
                        if (batch != null)
                            row.put(f, PrecisionService.round(this, m.fields.get(f), model,
                                    batch.get(id), null, id));
                        else row.put(f, read(model, id, f));
                    }
                }
                out.add(row);
            }
            return out;
        } finally {
            state.endBatch();
        }
    }

    /** Evaluates non-stored void Java compute columns once for a whole read batch. */
    private Map<String, Map<Integer, Object>> precomputeVoidNonStored(Model m, List<Integer> ids,
                                                                     Collection<String> cols) {
        if (ids == null || ids.isEmpty()) return Map.of();
        Map<String, Map<Integer, Object>> out = new LinkedHashMap<>();
        for (String f : cols) {
            if ("id".equals(f)) continue;
            FieldDef fd = m.fields.get(f);
            if (fd == null || m.proxyOf(f) != null) continue;
            if (fd.computeMethod != null && fd.computeVoid && !fd.store)
                out.put(f, evaluateComputeBatch(m.name, ids, fd));
        }
        return out;
    }

    /** Evaluates a computed field through its expression or Java compute method layer. */
    private Object evaluateCompute(String model, int id, FieldDef f) {
        if (f.related != null) {
            List<Object> values = Values.path(this, model, id, f.related);
            if (f.type == FieldType.ONE2MANY || f.type == FieldType.MANY2MANY)
                return Values.coerce(f, values);
            return Values.coerce(f, values.isEmpty() ? null : values.get(0));
        }
        if (f.computeMethod != null) {
            ComputeFrame frame = beginCompute(model, f.name, List.of(id));
            Object raw;
            try {
                raw = sudo().invoke(model, List.of(id), f.computeMethod);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(model + "." + f.computeMethod + " failed", e);
            } finally {
                endCompute(frame);
            }
            if (raw != null) return Values.coerce(f, raw);
            return Values.coerce(f, frame.staged.get(id));
        }
        Expr.Node node = state.compiled.computeIfAbsent(new Registry.FieldKey(model, f.name),
                k -> Expr.parse(f.compute));
        return Values.coerce(f, node.eval(this, model, id));
    }

    /** Evaluates a void Java compute method once for a whole flush batch. */
    private Map<Integer, Object> evaluateComputeBatch(String model, Collection<Integer> ids, FieldDef f) {
        ComputeFrame frame = beginCompute(model, f.name, ids);
        try {
            sudo().invoke(model, List.copyOf(ids), f.computeMethod);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + "." + f.computeMethod + " failed", e);
        } finally {
            endCompute(frame);
        }
        Map<Integer, Object> out = new LinkedHashMap<>();
        for (int id : ids) out.put(id, Values.coerce(f, frame.staged.get(id)));
        return out;
    }

    private void storeComputed(Registry.FieldKey key, FieldDef f, int id, Object computed)
            throws Exception {
        Object value = PrecisionService.round(this, f, key.model(), computed, null, id);
        Map<String, Object> row = store.get(key.model(), id);
        if (row == null || java.util.Objects.equals(row.get(key.field()), value)) return;
        Map<String, Object> updated = new LinkedHashMap<>(row);
        updated.put(key.field(), value);
        put(key.model(), id, updated);
        queueTriggers(key.model(), Set.of(key.field()), List.of(id));
    }

    public Object read(String model, int id, String field) {
        Model m = reg.model(model);
        if (m == null || m.abstractModel) return null;
        if (enforced()) {
            checkModel(model, "read");
            checkFields(model, List.of(field), "read");
            checkRecords(model, List.of(id), "read");
        }
        if ("display_name".equals(field)) return computeDisplayName(model, id);
        String[] proxy = m.proxyOf(field);
        if (proxy != null) {
            Object link = readRaw(model, id, proxy[1]);
            List<Integer> ids = Values.idsOf(link);
            return ids.isEmpty() ? null : sudo().read(proxy[0], ids.get(0), field);
        }
        FieldDef f = m.fields.get(field);
        if (f == null && !field.equals("id")) return null;
        if (f != null && f.isComputed() && !f.store) {
            return PrecisionService.round(this, f, model, evaluateCompute(model, id, f), null, id);
        }
        Object raw = readRaw(model, id, field);
        if (raw == null && f != null && f.inverse != null && f.comodel != null) {
            if (f.type == FieldType.MANY2MANY) return List.of();
            if (f.type == FieldType.ONE2MANY) {
                List<Integer> out = new ArrayList<>();
                Env internal = sudo();
                for (int cid : store.ids(f.comodel)) {
                    if (Values.idsOf(internal.read(f.comodel, cid, f.inverse)).contains(id)) out.add(cid);
                }
                return out;
            }
        }
        if (f != null && I18nService.isTranslatable(f) && f.type != FieldType.SELECTION)
            return jodoo.core.security.MaskingService.maskField(this, model, field,
                    I18nService.translateField(this, model, id, field, raw));
        return jodoo.core.security.MaskingService.maskField(this, model, field, raw);
    }

    private record Split(Map<String, Object> local,
                         Map<String, Map<String, Object>> delegated,
                         Map<String, String> links,
                         Set<String> proxyFields) {}

    /** Separates local writes from _inherits proxy writes, validating each against its owner model. */
    private Split splitDelegated(String model, Map<String, Object> vals) {
        Model m = requireModel(model);
        Map<String, Object> local = new LinkedHashMap<>();
        Map<String, Map<String, Object>> delegated = new LinkedHashMap<>();
        Map<String, String> links = new LinkedHashMap<>();
        Set<String> proxyFields = new LinkedHashSet<>();
        for (Map.Entry<String, Object> e : vals.entrySet()) {
            if (e.getKey().equals("id")) continue;
            String[] proxy = m.proxyOf(e.getKey());
            if (proxy == null) {
                local.put(e.getKey(), e.getValue());
            } else {
                FieldDef pf = requireField(proxy[0], e.getKey());
                delegated.computeIfAbsent(proxy[0], k -> new LinkedHashMap<>())
                        .put(e.getKey(), validate(pf, e.getValue()));
                links.put(proxy[0], proxy[1]);
                proxyFields.add(e.getKey());
            }
        }
        return new Split(local, delegated, links, proxyFields);
    }

    private Object defaultOf(String model, String field) {
        FieldDef f = requireField(model, field);
        return f.defaultValue == null ? null : Values.coerce(f, f.defaultValue);
    }

    public int create(String model, Map<String, Object> vals) throws Exception {
        checkWritable("create records");
        Set<String> declared = vals == null ? Set.of() : new LinkedHashSet<>(vals.keySet());
        Model target = requireConcrete(model);
        Map<String, Object> input = withDefaultContext(target, vals);
        checkModel(model, "create");
        checkAuditWritable(model, target, input);
        checkFields(model, localFieldNames(target, input.keySet()), "create");
        if (enforced()) CompanyService.checkCompany(this, model, input, null);
        recordWrite(model, "create", List.of(), declared);
        begin();
        try {
            Split split = splitDelegated(model, input);
            Map<String, Object> local = new LinkedHashMap<>(split.local);
            Map<String, Object> localized = new LinkedHashMap<>();
            if (!I18nService.isEnglish(I18nService.activeLang(this))) {
                for (Iterator<Map.Entry<String, Object>> it = local.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<String, Object> e = it.next();
                    FieldDef f = requireField(model, e.getKey());
                    if (I18nService.isTranslatable(f) && f.type != FieldType.SELECTION) {
                        localized.put(e.getKey(), e.getValue());
                        it.remove();
                    }
                }
            }
            split = new Split(local, split.delegated, split.links, split.proxyFields);
            Map<String, List<Command>> commands = extractCommands(model, local);
            split = new Split(local, split.delegated, split.links, split.proxyFields);
            for (Map.Entry<String, Map<String, Object>> de : split.delegated.entrySet()) {
                String delegate = de.getKey();
                String m2o = split.links.get(delegate);
                Object link = local.containsKey(m2o) ? local.get(m2o) : defaultOf(model, m2o);
                List<Integer> pids = Values.idsOf(link);
                if (pids.isEmpty()) {
                    local.put(m2o, create(delegate, de.getValue()));
                } else if (pids.size() == 1) {
                    write(delegate, pids, de.getValue());
                } else {
                    throw new IllegalArgumentException("ambiguous delegation link " + model + "." + m2o);
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            for (FieldDef f : reg.model(model).fields.values()) {
                if (reg.model(model).isProxyField(f.name)) continue;
                if (local.containsKey(f.name)) continue;
                if (f.defaultValue != null) {
                    row.put(f.name, Values.coerce(f, f.defaultValue));
                } else if (f.defaultMethod != null) {
                    Object computed = callDefaultMethod(model, f);
                    if (computed != null) row.put(f.name, validate(model, f, computed, row, null));
                }
            }
            for (Map.Entry<String, Object> e : local.entrySet()) {
                FieldDef f = requireField(model, e.getKey());
                if (f.readonly && f.isComputed()) continue;
                Object v = validate(model, f, e.getValue(), local, null);
                row.put(f.name, v);
                applyGeometrySidecar(row, f, v);
            }
            stampCreateAudit(target, row);
            if (target.transientModel && target.fields.containsKey("create_date")
                    && row.get("create_date") == null)
                row.put("create_date", Instant.now().toString());
            validateRequired(model, row);
            SpatialIndex index = SpatialIndex.of(store, reg);
            int id = store.insertNew(model, row);
            state.undo.add(() -> index.restore(model, id, null));
            state.undo.add(() -> store.delete(model, id));
            index.update(model, id, row);
            state.forget(model, id);
            if (parentStore(target))
                recomputeParentSubtree(model, id, parentPathBase(model, row.get(parentField(target))));
            for (FieldDef f : reg.model(model).fields.values())
                if (f.type == FieldType.MANY2MANY)
                    syncMany2ManyInverse(model, id, f, List.of(), Values.idsOf(row.get(f.name)));
            checkCreate(model, id);
            Set<String> changed = new HashSet<>(row.keySet());
            for (Map.Entry<String, List<Command>> ce : commands.entrySet()) {
                FieldDef cf = requireField(model, ce.getKey());
                applyCommandField(model, id, cf, ce.getValue());
                changed.add(cf.name);
            }
            changed.addAll(split.proxyFields);
            changed.addAll(localized.keySet());
            queueTriggers(model, changed, List.of(id));
            fireAutomation("on_create", model, List.of(id), changed);
            flush();
            for (Map.Entry<String, Object> e : localized.entrySet())
                I18nService.writeField(this, model, id, e.getKey(), e.getValue());
            checkUniqueConstraints(model, target, List.of(id));
            recordWrite(model, "create", List.of(id), declared);
            commit();
            return id;
        } catch (Exception e) { abort(); throw e; }
    }

    public void write(String model, Collection<Integer> ids, Map<String, Object> vals) throws Exception {
        checkWritable("write records");
        Set<String> declared = vals == null ? Set.of() : new LinkedHashSet<>(vals.keySet());
        Model modelDef = requireConcrete(model);
        if (modelDef.immutable) throw new IllegalArgumentException("records are immutable: " + model);
        checkModel(model, "write");
        checkAuditWritable(model, modelDef, vals);
        checkFields(model, localFieldNames(modelDef, vals.keySet()), "write");
        checkRecords(model, ids, "write");
        begin();
        try {
            List<Integer> target = List.copyOf(ids);
            recordWrite(model, "write", target, declared);
            Split split = splitDelegated(model, vals);
            Map<String, Object> local = new LinkedHashMap<>(split.local);
            Map<String, Object> localized = new LinkedHashMap<>();
            if (!I18nService.isEnglish(I18nService.activeLang(this))) {
                for (Iterator<Map.Entry<String, Object>> it = local.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<String, Object> e = it.next();
                    FieldDef f = requireField(model, e.getKey());
                    if (I18nService.isTranslatable(f) && f.type != FieldType.SELECTION) {
                        localized.put(e.getKey(), e.getValue());
                        it.remove();
                    }
                }
            }
            stampWriteAudit(modelDef, local, vals != null && !vals.isEmpty());
            split = new Split(local, split.delegated, split.links, split.proxyFields);
            Map<String, List<Command>> commands = extractCommands(model, local);
            split = new Split(local, split.delegated, split.links, split.proxyFields);
            for (Map.Entry<String, Object> e : localized.entrySet())
                for (int id : target) I18nService.writeField(this, model, id, e.getKey(), e.getValue());
            if (enforced()) for (int id : target)
                CompanyService.checkCompany(this, model, split.local, id);
            Set<String> changed = new LinkedHashSet<>(localized.keySet());
            Set<String> mutated = new LinkedHashSet<>(localized.keySet());
            Map<Integer, Map<String, Object>> pending = new LinkedHashMap<>();
            Map<Integer, Map<String, Object>> oldSnapshots = new LinkedHashMap<>();
            state.beginBatch();
            try {
                for (Map.Entry<String, Object> e : split.local.entrySet()) {
                    FieldDef f = requireField(model, e.getKey());
                    if (f.inverseMethod != null) {
                        Object v = validate(model, f, e.getValue(), split.local,
                                target.isEmpty() ? null : target.get(0));
                        for (int id : target) invokeInverse(model, f, id, v);
                        continue;
                    }
                    if (f.readonly && f.isComputed()) continue;
                    Object v = validate(model, f, e.getValue(), split.local,
                            target.isEmpty() ? null : target.get(0));
                    prefetch(model, target);
                    for (int id : target) {
                        Map<String, Object> row = state.cached(model, id);
                        if (row == null) continue;
                        if (!java.util.Objects.equals(row.get(f.name), v)) {
                            Map<String, Object> updated = new LinkedHashMap<>(row);
                            updated.put(f.name, v);
                            applyGeometrySidecar(updated, f, v);
                            state.cache(model, id, updated);
                            oldSnapshots.putIfAbsent(id, undoSnapshot(row));
                            pending.put(id, updated);
                            if (f.type == FieldType.MANY2MANY)
                                syncMany2ManyInverse(model, id, f,
                                        Values.idsOf(row.get(f.name)),
                                        Values.idsOf(updated.get(f.name)));
                            changed.add(f.name);
                            mutated.add(f.name);
                        }
                    }
                }
            } finally {
                state.endBatch();
            }
            if (!pending.isEmpty()) {
                lockRows(model, pending.keySet());
                Map<Integer, Long> expected = new LinkedHashMap<>();
                for (int id : pending.keySet())
                    expected.put(id, expectedRevision(model, id));
                Map<Integer, Long> revs = store.putAllIfRevision(model, expected, pending);
                SpatialIndex index = SpatialIndex.of(store, reg);
                for (Map.Entry<Integer, Long> e : revs.entrySet()) {
                    int id = e.getKey();
                    if (e.getValue() < 0)
                        throw new IllegalStateException(model + "#" + id + ": concurrent write conflict");
                    state.confirm(model, id, e.getValue());
                    Map<String, Object> snapshot = oldSnapshots.get(id);
                    state.undo.add(() -> index.restore(model, id, snapshot));
                    state.undo.add(() -> {
                        if (snapshot == null) store.delete(model, id);
                        else store.put(model, id, snapshot);
                    });
                    state.forget(model, id);
                }
                for (Map.Entry<Integer, Map<String, Object>> e : pending.entrySet())
                    index.update(model, e.getKey(), e.getValue());
            }
            String parentField = parentField(modelDef);
            if (parentStore(modelDef) && changed.contains(parentField)) {
                for (Map.Entry<Integer, Map<String, Object>> e : pending.entrySet()) {
                    Map<String, Object> old = oldSnapshots.get(e.getKey());
                    if (old == null || java.util.Objects.equals(old.get(parentField),
                            e.getValue().get(parentField))) continue;
                    String oldPath = old.get("parent_path") == null ? ""
                            : String.valueOf(old.get("parent_path"));
                    String base = parentPathBase(model, e.getValue().get(parentField));
                    if (!oldPath.isEmpty() && base.startsWith(oldPath))
                        throw new IllegalArgumentException("cyclic parent hierarchy: "
                                + model + "#" + e.getKey());
                    recomputeParentSubtree(model, e.getKey(), base);
                }
            }
            for (Map.Entry<String, Map<String, Object>> de : split.delegated.entrySet()) {
                String delegate = de.getKey();
                String m2o = split.links.get(delegate);
                for (int id : target) {
                    Map<String, Object> row = store.get(model, id);
                    if (row == null) continue;
                    List<Integer> pids = Values.idsOf(read(model, id, m2o));
                    if (pids.isEmpty()) {
                        Map<String, Object> updated = new LinkedHashMap<>(row);
                        updated.put(m2o, create(delegate, de.getValue()));
                        put(model, id, updated);
                        changed.add(m2o);
                        mutated.add(m2o);
                    } else if (pids.size() == 1) {
                        write(delegate, pids, de.getValue());
                    } else {
                        throw new IllegalArgumentException("ambiguous delegation link " + model + "." + m2o);
                    }
                }
            }
            for (Map.Entry<String, List<Command>> ce : commands.entrySet()) {
                FieldDef cf = requireField(model, ce.getKey());
                for (int id : target) {
                    if (store.get(model, id) == null) continue;
                    applyCommandField(model, id, cf, ce.getValue());
                }
                changed.add(cf.name);
                mutated.add(cf.name);
            }
            changed.addAll(split.proxyFields);
            mutated.addAll(split.proxyFields);
            if (changed.isEmpty()) { commit(); return; }
            state.beginBatch();
            try {
                prefetch(model, target);
                for (int id : target) validateRequired(model, state.cached(model, id));
            } finally {
                state.endBatch();
            }
            queueTriggers(model, changed, target);
            fireAutomation("on_write", model, target, changed);
            fireTrack(model, oldSnapshots, pending, changed);
            fireBusWrite(model, target, changed);
            flush();
            checkUniqueConstraints(model, modelDef, target);
            Set<String> recorded = new LinkedHashSet<>(mutated);
            recorded.retainAll(declared);
            if (!recorded.isEmpty()) recordWrite(model, "write", target, recorded);
            commit();
        } catch (Exception e) { abort(); throw e; }
    }

    /**
     * Enforces declarative unique constraints after computes settle, serializing
     * concurrent writers per constraint and rolling back on conflict.
     */
    private void checkUniqueConstraints(String model, Model def, Collection<Integer> ids) {
        if (def.sqlConstraints.isEmpty() || ids.isEmpty()) return;
        List<SqlConstraintDef> constraints = new ArrayList<>(def.sqlConstraints);
        constraints.sort((a, b) -> a.name().compareTo(b.name()));
        for (SqlConstraintDef c : constraints) {
            if (state.lockedUnique.add(model + "\0" + c.name()))
                state.uniqueLocks.add(store.lockUnique(model, c.name()));
            for (int id : ids) {
                Map<String, Object> row = store.get(model, id);
                if (row == null) continue;
                Map<String, Object> key = new LinkedHashMap<>();
                boolean complete = true;
                for (String field : c.fields()) {
                    Object value = row.get(field);
                    if (value == null) { complete = false; break; }
                    key.put(field, value);
                }
                if (!complete) continue;
                if (store.uniqueConflict(model, key, id)) {
                    String message = c.message() == null || c.message().isEmpty()
                            ? "unique constraint " + c.name() + " violated on " + model
                            : c.message();
                    throw new IllegalArgumentException(message);
                }
            }
        }
    }

    /** Runs a computed field's inverse method inside the current write transaction. */
    private void invokeInverse(String model, FieldDef f, int id, Object value) throws Exception {
        String key = model + "." + f.name + "#" + id;
        if (!state.inverseActive.add(key))
            throw new IllegalStateException(model + "." + f.name + ": recursive inverse write");
        try {
            try {
                sudo().invoke(model, List.of(id), f.inverseMethod, value);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(model + "." + f.inverseMethod + " failed", e);
            }
        } finally {
            state.inverseActive.remove(key);
        }
    }

    /** Evaluates one computed field against this Env (used by onchange staged evaluation). */
    Object computeField(String model, int id, FieldDef f) {
        return evaluateCompute(model, id, f);
    }

    @FunctionalInterface
    public interface TxWork<T> { T run() throws Exception; }

    /** Runs work inside one undo-log transaction; any exception rolls back all writes. */
    public <T> T inTransaction(TxWork<T> work) throws Exception {
        begin();
        try {
            T result = work.run();
            commit();
            return result;
        } catch (Exception e) { abort(); throw e; }
        catch (Error e) { abort(); throw e; }
    }

    /** Unlinks records with Odoo ondelete propagation: cascade / set null / restrict. */
    public void unlink(String model, Collection<Integer> ids) {
        unlink(model, ids, false);
    }

    /**
     * Unlinks records; {@code uninstall} marks module-uninstall and retention
     * cleanup so {@code @ondelete(at_uninstall = false)} guards are skipped and
     * append-only immutable records owned by the module can be removed.
     */
    public void unlink(String model, Collection<Integer> ids, boolean uninstall) {
        checkWritable("unlink records");
        requireConcrete(model);
        if (requireModel(model).immutable && !uninstall)
            throw new IllegalArgumentException("records are immutable: " + model);
        checkModel(model, "unlink");
        checkRecords(model, ids, "unlink");
        boolean tx = needsUnlinkTx(model) || state.txDepth > 0;
        if (tx) begin();
        else state.undo.clear();
        try {
            state.beginBatch();
            try {
                Set<String> visited = new HashSet<>();
                unlinkCascade(model, ids, visited, tx, uninstall);
            } finally {
                state.endBatch();
            }
            try {
                fireAutomation("on_unlink", model, List.copyOf(ids), Set.of());
                flush();
            } catch (Exception e) { throw new IllegalStateException(e); }
            commit();
        } catch (RuntimeException e) { abort(); throw e; }
    }

    /** True when cascade propagation can write (SET_NULL) and therefore needs a store transaction. */
    private boolean needsUnlinkTx(String model) {
        Set<String> seen = new HashSet<>();
        java.util.Deque<String> queue = new java.util.ArrayDeque<>();
        queue.add(model);
        while (!queue.isEmpty()) {
            String m = queue.poll();
            if (!seen.add(m)) continue;
            Model def = reg.model(m);
            if (def == null) continue;
            for (FieldDef f : def.fields.values())
                if (f.type == FieldType.ONE2MANY && f.inverse != null && f.comodel != null) {
                    if (f.ondelete == OnDelete.SET_NULL || f.ondelete == OnDelete.SET_DEFAULT) return true;
                    if (f.ondelete == null || f.ondelete == OnDelete.CASCADE) queue.add(f.comodel);
                }
            for (Registry.IncomingRef ref : reg.incomingReferences(m)) {
                OnDelete action = ref.field().ondelete;
                if (action == OnDelete.SET_NULL || action == OnDelete.SET_DEFAULT) return true;
                if (action == null || action == OnDelete.CASCADE) queue.add(ref.model());
            }
        }
        return false;
    }

    private void unlinkCascade(String model, Collection<Integer> ids, Set<String> visited,
                               boolean tx, boolean uninstall) {
        List<Integer> batch = new ArrayList<>();
        for (int id : ids) if (visited.add(model + "#" + id)) batch.add(id);
        if (batch.isEmpty()) return;
        Model m = requireConcrete(model);
        recordWrite(model, "unlink", batch, Set.of());
        runUnlinkGuards(model, batch, uninstall);
        Set<Integer> batchSet = new LinkedHashSet<>(batch);
        Map<String, List<Integer>> cascades = new LinkedHashMap<>();
        List<Object> keys = new ArrayList<>(batch.size());
        for (int id : batch) keys.add(Store.indexKey(id));

        // Own o2m fields take precedence over the child's m2o set-null (Odoo cascade).
        for (FieldDef f : m.fields.values()) {
            if (f.type != FieldType.ONE2MANY || f.inverse == null || f.comodel == null) continue;
            Model childModel = reg.model(f.comodel);
            if (childModel == null || childModel.abstractModel
                    || !childModel.fields.containsKey(f.inverse)) continue;
            OnDelete action = f.ondelete != null ? f.ondelete : OnDelete.CASCADE;
            Set<Integer> indexed = store.indexLookupAny(f.comodel, f.inverse, keys);
            List<Integer> childIds = indexed == null ? store.ids(f.comodel) : new ArrayList<>(indexed);
            prefetch(f.comodel, childIds);
            for (int cid : childIds) {
                Map<String, Object> row = state.cached(f.comodel, cid);
                if (row == null) continue;
                List<Integer> parentIds = Values.idsOf(row.get(f.inverse));
                parentIds.retainAll(batchSet);
                if (parentIds.isEmpty()) continue;
                switch (action) {
                    case RESTRICT -> throw new IllegalArgumentException(
                            "cannot delete " + model + "#" + parentIds.get(0) + ": has "
                                    + f.comodel + " children");
                    case CASCADE -> cascades.computeIfAbsent(f.comodel, k -> new ArrayList<>()).add(cid);
                    case SET_NULL -> {
                        Map<String, Object> updated = new LinkedHashMap<>(row);
                        updated.put(f.inverse, null);
                        recordWrite(f.comodel, "write", List.of(cid), Set.of(f.inverse));
                        put(f.comodel, cid, updated);
                        queueTriggers(f.comodel, Set.of(f.inverse), List.of(cid));
                    }
                    case SET_DEFAULT -> {
                        FieldDef inverse = childModel.fields.get(f.inverse);
                        Object next = inverse == null ? null : defaultForOnDelete(f.comodel, inverse);
                        Map<String, Object> updated = new LinkedHashMap<>(row);
                        updated.put(f.inverse, next);
                        recordWrite(f.comodel, "write", List.of(cid), Set.of(f.inverse));
                        put(f.comodel, cid, updated);
                        if (parentStore(childModel) && parentField(childModel).equals(f.inverse))
                            recomputeParentSubtree(f.comodel, cid,
                                    parentPathBase(f.comodel, next));
                        queueTriggers(f.comodel, Set.of(f.inverse), List.of(cid));
                    }
                }
            }
        }
        // Incoming m2o/m2m references: references held by other records toward this record.
        for (Registry.IncomingRef ref : reg.incomingReferences(model)) {
            FieldDef f = ref.field();
            String owner = ref.model();
            OnDelete action = f.ondelete != null ? f.ondelete : OnDelete.SET_NULL;
            Set<Integer> indexed = store.indexLookupAny(owner, f.name, keys);
            List<Integer> otherIds = indexed == null ? store.ids(owner) : new ArrayList<>(indexed);
            prefetch(owner, otherIds);
            for (int oid : otherIds) {
                Map<String, Object> row = state.cached(owner, oid);
                if (row == null) continue;
                List<Integer> refs = Values.idsOf(row.get(f.name));
                List<Integer> hit = new ArrayList<>(refs);
                hit.retainAll(batchSet);
                if (hit.isEmpty()) continue;
                switch (action) {
                    case RESTRICT -> throw new IllegalArgumentException(
                            "cannot delete " + model + "#" + hit.get(0) + ": referenced by "
                                    + owner + "." + f.name);
                    case CASCADE -> cascades.computeIfAbsent(owner, k -> new ArrayList<>()).add(oid);
                    case SET_NULL -> {
                        List<Integer> remaining = new ArrayList<>(refs);
                        remaining.removeAll(batchSet);
                        Map<String, Object> updated = new LinkedHashMap<>(row);
                        updated.put(f.name, f.type == FieldType.MANY2ONE ? null : remaining);
                        recordWrite(owner, "write", List.of(oid), Set.of(f.name));
                        put(owner, oid, updated);
                        if (parentStore(reg.model(owner)) && parentField(reg.model(owner)).equals(f.name))
                            recomputeParentSubtree(owner, oid, "");
                        queueTriggers(owner, Set.of(f.name), List.of(oid));
                    }
                    case SET_DEFAULT -> {
                        Object next;
                        if (f.type == FieldType.MANY2ONE) {
                            next = defaultForOnDelete(owner, f);
                        } else {
                            Object declared = defaultForOnDelete(owner, f);
                            if (declared != null) {
                                next = declared;
                            } else {
                                List<Integer> remaining = new ArrayList<>(refs);
                                remaining.removeAll(batchSet);
                                next = remaining;
                            }
                        }
                        Map<String, Object> updated = new LinkedHashMap<>(row);
                        updated.put(f.name, next);
                        recordWrite(owner, "write", List.of(oid), Set.of(f.name));
                        put(owner, oid, updated);
                        if (parentStore(reg.model(owner)) && parentField(reg.model(owner)).equals(f.name))
                            recomputeParentSubtree(owner, oid,
                                    parentPathBase(owner, next));
                        queueTriggers(owner, Set.of(f.name), List.of(oid));
                    }
                }
            }
        }
        for (Map.Entry<String, List<Integer>> e : cascades.entrySet())
            unlinkCascade(e.getKey(), e.getValue(), visited, tx, uninstall);
        SpatialIndex index = SpatialIndex.of(store, reg);
        if (tx) {
            Map<Integer, Map<String, Object>> removed = store.deleteAll(model, batch);
            for (Map.Entry<Integer, Map<String, Object>> e : removed.entrySet()) {
                int id = e.getKey();
                Map<String, Object> snapshot = undoSnapshot(e.getValue());
                state.undo.add(() -> index.restore(model, id, snapshot));
                state.undo.add(() -> store.put(model, id, snapshot));
                index.remove(model, id, null);
            }
        } else {
            store.deleteBatch(model, batch);
            for (int id : batch) index.remove(model, id, null);
        }
        for (int id : batch) state.forget(model, id);
    }

    /** Runs declared @ondelete guard layers before deleting the batch. */
    private void runUnlinkGuards(String model, List<Integer> batch, boolean uninstall) {
        Model m = reg.model(model);
        if (m == null || m.ondeleteMethods.isEmpty()) return;
        for (Map.Entry<String, Boolean> guard : m.ondeleteMethods.entrySet()) {
            if (uninstall && !Boolean.TRUE.equals(guard.getValue())) continue;
            try {
                sudo().invoke(model, List.copyOf(batch), guard.getKey());
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(model + "." + guard.getKey() + " failed", e);
            }
        }
    }

    public List<Integer> search(String model, List<Object> domain) {
        return search(model, Query.of().domain(domain));
    }

    /**
     * Odoo default_get semantics: field defaults overridden by context default_*
     * values, coerced and validated, and filtered by field-level ACL visibility.
     */
    public Map<String, Object> defaultGet(String model, List<String> fields) throws Exception {
        Model m = requireConcrete(model);
        checkModel(model, "read");
        List<String> names = fields == null || fields.isEmpty() ? m.fieldOrder() : fields;
        Set<String> visible = enforced() ? acl.visibleFields(this, model) : null;
        Map<String, Object> out = new LinkedHashMap<>();
        for (String name : names) {
            if (visible != null && !visible.contains(name)) continue;
            FieldDef f = m.fields.get(name);
            if (f == null || m.isProxyField(name)) continue;
            Object def = context.get("default_" + name);
            if (def == null) def = f.defaultValue;
            if (def == null && f.defaultMethod != null) def = callDefaultMethod(model, f);
            if (def == null && "company_id".equals(name) && shouldDefaultCompany(m))
                def = CompanyService.currentCompany(this);
            if (def == null && f.companyDependent)
                def = FlexService.companyValue(this, model, 0, name);
            if (def != null) out.put(name, validate(model, f, Values.coerce(f, def), null, null));
        }
        return out;
    }

    /** Odoo name_create semantics: create a record from its rec_name and return [id, display_name]. */
    public List<Object> nameCreate(String model, String name) throws Exception {
        Model m = requireConcrete(model);
        if (name == null || name.isBlank()) throw new IllegalArgumentException("name is required");
        int id = create(model, Map.of(m.recName, name));
        List<Map<String, Object>> got = nameGet(model, List.of(id));
        return got.isEmpty() ? List.of(id, name) : List.of(id, got.get(0).get("name"));
    }

    /** Odoo fields_get projection: ACL-visible, localized metadata for one model. */
    public Map<String, Object> fieldsGet(String model, List<String> requested) {
        return fieldsGet(model, requested, null);
    }

    /**
     * Odoo 20 fields_get projection: omits fields the caller cannot read, marks
     * fields the caller cannot write {@code readonly}, localizes labels and
     * selections, and keeps only the requested metadata {@code attributes}
     * (all attributes when null or empty).
     */
    public Map<String, Object> fieldsGet(String model, List<String> requested,
                                         List<String> attributes) {
        requireModel(model);
        Map<String, Object> all = ModelIntrospector.fieldsGet(reg, model, (scope, src) -> {
            if (scope.startsWith("label:")) return I18nService.gettext(this, src);
            String ref = scope.substring(scope.indexOf(':') + 1);
            int dot = ref.lastIndexOf('.');
            return dot > 0 ? I18nService.selectionLabel(this, ref.substring(0, dot),
                    ref.substring(dot + 1), src) : src;
        });
        Set<String> only = requested == null || requested.isEmpty()
                ? null : new LinkedHashSet<>(requested);
        Set<String> visible = enforced() ? acl.visibleFields(this, model) : null;
        Set<String> writable = enforced() ? acl.writableFields(this, model) : null;
        Set<String> keep = attributes == null || attributes.isEmpty()
                ? null : new LinkedHashSet<>(attributes);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : all.entrySet()) {
            if (only != null && !only.contains(e.getKey())) continue;
            if (visible != null && !visible.contains(e.getKey())) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) e.getValue();
            if (writable != null && !writable.contains(e.getKey())) meta.put("readonly", true);
            if (keep != null) {
                Map<String, Object> filtered = new LinkedHashMap<>();
                for (Map.Entry<String, Object> a : meta.entrySet())
                    if (keep.contains(a.getKey())) filtered.put(a.getKey(), a.getValue());
                out.put(e.getKey(), filtered);
            } else {
                out.put(e.getKey(), meta);
            }
        }
        return out;
    }

    private static final Set<String> AUDIT_FIELDS =
            Set.of("create_uid", "write_uid", "create_date", "write_date");

    /** Rejects caller-supplied audit fields on logAccess models; sudo/system writes stay allowed. */
    private void checkAuditWritable(String model, Model def, Map<String, Object> vals) {
        if (!def.logAccess || uid == SUPERUSER_ID || vals == null || vals.isEmpty()) return;
        for (String audit : AUDIT_FIELDS)
            if (vals.containsKey(audit))
                throw new IllegalArgumentException(model + "." + audit + " is readonly");
    }

    /** Stamps create_uid/create_date and initial write_uid/write_date on logAccess creates. */
    private void stampCreateAudit(Model def, Map<String, Object> row) {
        if (!def.logAccess) return;
        String now = Instant.now().toString();
        if (uid == SUPERUSER_ID) {
            row.putIfAbsent("create_uid", uid);
            row.putIfAbsent("create_date", now);
            row.putIfAbsent("write_uid", uid);
            row.putIfAbsent("write_date", now);
        } else {
            row.put("create_uid", uid);
            row.put("create_date", now);
            row.put("write_uid", uid);
            row.put("write_date", now);
        }
    }

    /** Stamps write_uid/write_date on logAccess writes; sudo/system explicit values are kept. */
    private void stampWriteAudit(Model def, Map<String, Object> local, boolean hasInput) {
        if (!def.logAccess || !hasInput) return;
        String now = Instant.now().toString();
        if (uid == SUPERUSER_ID) {
            local.putIfAbsent("write_uid", uid);
            local.putIfAbsent("write_date", now);
        } else {
            local.put("write_uid", uid);
            local.put("write_date", now);
        }
    }

    /**
     * Odoo copy(): duplicates each source record into a new record inside one
     * transaction, honoring {@code Field.copy}, defaults overrides, one2many child
     * copies and delegated {@code _inherits} records.
     */
    public List<Integer> copy(String model, Collection<Integer> ids,
                              Map<String, Object> defaults) throws Exception {
        checkWritable("copy records");
        requireConcrete(model);
        checkModel(model, "read");
        List<Integer> source = ids == null ? List.of() : List.copyOf(ids);
        checkRecords(model, source, "read");
        Map<String, Object> overrides = new LinkedHashMap<>();
        if (defaults != null)
            for (Map.Entry<String, Object> e : defaults.entrySet())
                if (!"id".equals(e.getKey())) overrides.put(e.getKey(), e.getValue());
        if (source.isEmpty()) return List.of();
        return inTransaction(() -> {
            List<Integer> out = new ArrayList<>();
            for (int id : source)
                out.add(copyOne(model, id, overrides, new HashSet<>(), 0));
            return List.copyOf(out);
        });
    }

    private int copyOne(String model, int id, Map<String, Object> overrides,
                        Set<String> guard, int depth) throws Exception {
        if (depth > 32) throw new IllegalArgumentException("copy nesting too deep: " + model + "#" + id);
        if (!guard.add(model + "#" + id))
            throw new IllegalArgumentException("cyclic copy through " + model + "#" + id);
        try {
            Model m = requireConcrete(model);
            if (store.get(model, id) == null)
                throw new IllegalArgumentException("missing " + model + " record #" + id);
            Map<String, Object> vals = new LinkedHashMap<>();
            Map<String, List<Integer>> childO2m = new LinkedHashMap<>();
            Map<String, String> linkFields = new LinkedHashMap<>();
            for (Map.Entry<String, String> d : m.delegates().entrySet())
                linkFields.put(d.getValue(), d.getKey());
            for (FieldDef f : m.fields.values()) {
                if ("id".equals(f.name) || AUDIT_FIELDS.contains(f.name)) continue;
                if (!f.copy || !f.store) continue;
                if (m.isProxyField(f.name) || linkFields.containsKey(f.name)) continue;
                Object v = read(model, id, f.name);
                if (f.type == FieldType.ONE2MANY) {
                    List<Integer> childIds = Values.idsOf(v);
                    if (!childIds.isEmpty() && f.inverse != null
                            && !overrides.containsKey(f.name))
                        childO2m.put(f.name, childIds);
                    continue;
                }
                if (v == null) continue;
                vals.put(f.name, v);
            }
            for (Map.Entry<String, String> link : linkFields.entrySet()) {
                String linkField = link.getKey();
                if (overrides.containsKey(linkField)) continue;
                List<Integer> links = Values.idsOf(read(model, id, linkField));
                if (links.size() == 1)
                    vals.put(linkField, copyOne(link.getValue(), links.get(0),
                            Map.of(), guard, depth + 1));
            }
            for (String key : overrides.keySet())
                if (!m.fields.containsKey(key))
                    throw new IllegalArgumentException("unknown field " + model + "." + key
                            + " in copy defaults");
            vals.putAll(overrides);
            int newId = createViaChain(model, vals);
            for (Map.Entry<String, List<Integer>> e : childO2m.entrySet()) {
                FieldDef f = m.fields.get(e.getKey());
                for (int cid : e.getValue()) {
                    Map<String, Object> childDefaults = new LinkedHashMap<>();
                    childDefaults.put(f.inverse, newId);
                    copyOne(f.comodel, cid, childDefaults, guard, depth + 1);
                }
            }
            return newId;
        } finally {
            guard.remove(model + "#" + id);
        }
    }

    private int createViaChain(String model, Map<String, Object> vals) throws Exception {
        Object result = CrudMethods.invoke(this, model, "create", List.of(), vals);
        if (result == CrudMethods.PASSTHROUGH) return create(model, vals);
        if (!(result instanceof Number n))
            throw new IllegalArgumentException(model + ".create must return a record id");
        int id;
        try {
            id = new java.math.BigDecimal(n.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException(model + ".create must return a positive integer id");
        }
        if (id <= 0) throw new IllegalArgumentException(model + ".create must return a positive integer id");
        return id;
    }

    /** Atomic batch create: each item runs through a declared create override or base create. */
    public List<Integer> createMulti(String model, List<Map<String, Object>> valuesList)
            throws Exception {
        checkWritable("create records");
        requireConcrete(model);
        if (valuesList == null)
            throw new IllegalArgumentException("create_multi requires a list of value maps");
        List<Map<String, Object>> items = new ArrayList<>(valuesList.size());
        for (Object item : valuesList) {
            if (!(item instanceof Map<?, ?> map))
                throw new IllegalArgumentException("create_multi expects a list of value maps");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getKey() == null)
                    throw new IllegalArgumentException("create_multi value map key is required");
                copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            items.add(copy);
        }
        if (items.isEmpty()) return List.of();
        return inTransaction(() -> {
            List<Integer> out = new ArrayList<>(items.size());
            for (Map<String, Object> item : items) {
                Object over = CrudMethods.invoke(this, model, "create", List.of(), item);
                if (over == CrudMethods.PASSTHROUGH) {
                    out.add(create(model, item));
                } else if (over instanceof Number n) {
                    out.add(n.intValue());
                } else {
                    throw new IllegalArgumentException(model + ".create must return a record id");
                }
            }
            return List.copyOf(out);
        });
    }

    private Object callDefaultMethod(String model, FieldDef f) throws Exception {
        Object raw;
        try {
            raw = sudo().invoke(model, List.of(), f.defaultMethod);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + "." + f.defaultMethod + " failed", e);
        }
        return raw;
    }

    private Object defaultForOnDelete(String model, FieldDef f) {
        Object raw = f.defaultValue;
        if (raw == null && f.defaultMethod != null) {
            try {
                raw = callDefaultMethod(model, f);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(model + "." + f.defaultMethod + " failed", e);
            }
        }
        if (raw == null) return null;
        return validate(model, f, raw, null, null);
    }

    private void requireComodel(FieldDef f, int id) {
        if (id <= 0 || f.comodel == null || reg.model(f.comodel) == null
                || store.get(f.comodel, id) == null)
            throw new IllegalArgumentException("missing " + f.comodel + " record #" + id);
    }

    private List<Command> toCommands(String model, FieldDef f, Object value) {
        if (value instanceof Command c) return List.of(c);
        if (!(value instanceof Collection<?> col) || col.isEmpty()) return null;
        boolean hasCommands = false;
        for (Object item : col)
            if (item instanceof Command || item instanceof List<?>) { hasCommands = true; break; }
        if (!hasCommands) return null;
        List<Command> out = new ArrayList<>(col.size());
        for (Object item : col) {
            if (item instanceof Number)
                throw new IllegalArgumentException("cannot mix record ids and commands for "
                        + model + "." + f.name);
            out.add(Command.from(item));
        }
        return out;
    }

    private Map<String, List<Command>> extractCommands(String model, Map<String, Object> local) {
        Map<String, List<Command>> out = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, Object>> it = local.entrySet().iterator(); it.hasNext();) {
            Map.Entry<String, Object> e = it.next();
            FieldDef f = requireField(model, e.getKey());
            boolean x2m = f.type == FieldType.ONE2MANY || f.type == FieldType.MANY2MANY;
            if (!x2m) {
                if (e.getValue() instanceof Command)
                    throw new IllegalArgumentException("commands are only valid for x2many fields: "
                            + model + "." + f.name);
                continue;
            }
            List<Command> commands = toCommands(model, f, e.getValue());
            if (commands == null) continue;
            it.remove();
            if (f.readonly && f.isComputed()) continue;
            out.put(f.name, commands);
        }
        return out;
    }

    private void applyCommandField(String model, int ownerId, FieldDef f,
                                   List<Command> commands) throws Exception {
        if (store.get(model, ownerId) == null)
            throw new IllegalArgumentException("missing " + model + " record #" + ownerId);
        if (f.type == FieldType.MANY2MANY) {
            applyMany2manyCommands(model, ownerId, f, commands);
        } else if (f.type == FieldType.ONE2MANY) {
            applyOne2manyCommands(model, ownerId, f, commands);
        } else {
            throw new IllegalArgumentException("commands are only valid for x2many fields: "
                    + model + "." + f.name);
        }
    }

    private void applyMany2manyCommands(String model, int ownerId, FieldDef f,
                                        List<Command> commands) throws Exception {
        Map<String, Object> row = state.cached(model, ownerId);
        if (row == null) row = store.get(model, ownerId);
        if (row == null) throw new IllegalArgumentException("missing " + model + " record #" + ownerId);
        List<Integer> current = new ArrayList<>(Values.idsOf(row.get(f.name)));
        for (Command c : commands) {
            c.checkTarget(this, f.comodel, model + "." + f.name);
            switch (c.code()) {
                case Command.CREATE -> {
                    int created = create(f.comodel, c.values());
                    if (!current.contains(created)) current.add(created);
                }
                case Command.UPDATE -> {
                    requireComodel(f, c.id());
                    write(f.comodel, List.of(c.id()), c.values());
                }
                case Command.DELETE -> {
                    requireComodel(f, c.id());
                    unlink(f.comodel, List.of(c.id()));
                    current.remove(Integer.valueOf(c.id()));
                }
                case Command.UNLINK -> {
                    requireComodel(f, c.id());
                    current.remove(Integer.valueOf(c.id()));
                }
                case Command.LINK -> {
                    for (int id : c.ids()) {
                        requireComodel(f, id);
                        if (!current.contains(id)) current.add(id);
                    }
                }
                case Command.CLEAR -> current.clear();
                case Command.SET -> {
                    List<Integer> next = new ArrayList<>();
                    for (int id : c.ids()) {
                        requireComodel(f, id);
                        if (!next.contains(id)) next.add(id);
                    }
                    current = next;
                }
                default -> throw new IllegalArgumentException("unknown x2many command code: " + c.code());
            }
        }
        writeM2mIds(model, ownerId, f, current);
    }

    private void writeM2mIds(String model, int ownerId, FieldDef f, List<Integer> next) {
        Map<String, Object> row = state.cached(model, ownerId);
        if (row == null) row = store.get(model, ownerId);
        if (row == null) throw new IllegalArgumentException("missing " + model + " record #" + ownerId);
        List<Integer> old = Values.idsOf(row.get(f.name));
        if (old.equals(next)) return;
        Map<String, Object> updated = new LinkedHashMap<>(row);
        updated.put(f.name, List.copyOf(next));
        put(model, ownerId, updated);
        syncMany2ManyInverse(model, ownerId, f, old, next);
        queueTriggers(model, Set.of(f.name), List.of(ownerId));
    }

    private void applyOne2manyCommands(String model, int ownerId, FieldDef f,
                                       List<Command> commands) throws Exception {
        if (f.inverse == null || reg.model(f.comodel) == null
                || !reg.model(f.comodel).fields.containsKey(f.inverse))
            throw new IllegalArgumentException("one2many field has no inverse link: "
                    + model + "." + f.name);
        List<Integer> current = childrenOf(f, ownerId);
        for (Command c : commands) {
            c.checkTarget(this, f.comodel, model + "." + f.name);
            switch (c.code()) {
                case Command.CREATE -> {
                    Map<String, Object> vals = new LinkedHashMap<>(c.values());
                    vals.put(f.inverse, ownerId);
                    int cid = create(f.comodel, vals);
                    if (!current.contains(cid)) current.add(cid);
                }
                case Command.UPDATE -> {
                    requireComodel(f, c.id());
                    write(f.comodel, List.of(c.id()), c.values());
                }
                case Command.DELETE -> {
                    requireComodel(f, c.id());
                    unlink(f.comodel, List.of(c.id()));
                    current.remove(Integer.valueOf(c.id()));
                }
                case Command.UNLINK -> {
                    requireComodel(f, c.id());
                    write(f.comodel, List.of(c.id()), singleField(f.inverse, null));
                    current.remove(Integer.valueOf(c.id()));
                }
                case Command.LINK -> {
                    for (int id : c.ids()) {
                        requireComodel(f, id);
                        write(f.comodel, List.of(id), singleField(f.inverse, ownerId));
                        if (!current.contains(id)) current.add(id);
                    }
                }
                case Command.CLEAR -> {
                    if (!current.isEmpty())
                        write(f.comodel, List.copyOf(current), singleField(f.inverse, null));
                    current.clear();
                }
                case Command.SET -> {
                    List<Integer> next = new ArrayList<>();
                    for (int id : c.ids()) {
                        requireComodel(f, id);
                        if (!next.contains(id)) next.add(id);
                    }
                    List<Integer> detach = new ArrayList<>();
                    for (int id : current) if (!next.contains(id)) detach.add(id);
                    if (!detach.isEmpty())
                        write(f.comodel, detach, singleField(f.inverse, null));
                    List<Integer> attach = new ArrayList<>();
                    for (int id : next) if (!current.contains(id)) attach.add(id);
                    if (!attach.isEmpty())
                        write(f.comodel, attach, singleField(f.inverse, ownerId));
                    current = next;
                }
                default -> throw new IllegalArgumentException("unknown x2many command code: " + c.code());
            }
        }
        queueTriggers(model, Set.of(f.name), List.of(ownerId));
    }

    private static Map<String, Object> singleField(String name, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(name, value);
        return out;
    }

    private List<Integer> childrenOf(FieldDef f, int ownerId) {
        Set<Integer> indexed = store.indexLookupAny(f.comodel, f.inverse,
                List.of(Store.indexKey(ownerId)));
        List<Integer> candidates = indexed == null ? store.ids(f.comodel)
                : new ArrayList<>(indexed);
        List<Integer> out = new ArrayList<>();
        for (int cid : candidates) {
            Object v = sudo().read(f.comodel, cid, f.inverse);
            if (Values.idsOf(v).contains(ownerId)) out.add(cid);
        }
        return out;
    }

    /** Odoo TransientModel._transient_vacuum using the current clock. */
    public int transientVacuum(String model) throws Exception {
        return transientVacuum(model, System.currentTimeMillis());
    }

    /** Expires transient rows by age and count through {@link #unlink}, preserving cascades and undo. */
    public int transientVacuum(String model, long nowMillis) throws Exception {
        Model m = requireConcrete(model);
        if (!m.transientModel) throw new IllegalArgumentException("not a transient model: " + model);
        if (m.transientMaxHours <= 0 && m.transientMaxCount <= 0) return 0;
        List<Integer> ids = store.ids(model);
        Map<Integer, Map<String, Object>> rows = store.getAll(model, ids);
        List<Integer> expired = new ArrayList<>();
        List<Map.Entry<Integer, Long>> dated = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = rows.get(id);
            long created = createdMillis(row == null ? null : row.get("create_date"));
            if (m.transientMaxHours > 0
                    && (created <= 0 || nowMillis - created > m.transientMaxHours * 3_600_000L))
                expired.add(id);
            else dated.add(Map.<Integer, Long>entry(id, created));
        }
        if (m.transientMaxCount > 0 && dated.size() > m.transientMaxCount) {
            dated.sort((a, b) -> {
                int c = Long.compare(a.getValue(), b.getValue());
                return c != 0 ? c : Integer.compare(a.getKey(), b.getKey());
            });
            for (int i = 0; i < dated.size() - m.transientMaxCount; i++)
                expired.add(dated.get(i).getKey());
        }
        if (expired.isEmpty()) return 0;
        unlink(model, expired);
        return expired.size();
    }

    private static long createdMillis(Object value) {
        if (value == null) return -1L;
        if (value instanceof Number n) return n.longValue();
        String s = String.valueOf(value).trim();
        try { return Instant.parse(s).toEpochMilli(); }
        catch (RuntimeException ignored) { /* fall through */ }
        try { return OffsetDateTime.parse(s).toInstant().toEpochMilli(); }
        catch (RuntimeException ignored) { /* fall through */ }
        try { return Long.parseLong(s); }
        catch (NumberFormatException ignored) { return -1L; }
    }

    public List<Integer> search(String model, Query query) {
        Query q = withDefaultOrder(model, scoped(query));
        requireConcrete(model);
        checkModel(model, "read");
        checkDomainFields(model, q.domain);
        List<Object> rule = ruleDomain(model, "read");
        Env evalEnv = sudo();
        state.beginBatch();
        try {
            List<Object> eff = q.effectiveDomain(model, reg);
            CandidateResult cr = candidateRows(model, eff, rule, q, true);
            Domain.Compiled compiled = Domain.compile(evalEnv, model, eff, this);
            Domain.Compiled ruleCompiled = rule.isEmpty() ? null : Domain.compile(evalEnv, model, rule, this);
            List<Integer> matched = new ArrayList<>();
            for (int id : cr.ids)
                if (compiled.match(evalEnv, id, state.cached(model, id))
                        && (ruleCompiled == null || ruleCompiled.match(evalEnv, id)))
                    matched.add(id);
            return (cr.paged ? q.withoutPaging() : q).select(evalEnv, model, matched);
        } finally {
            state.endBatch();
        }
    }

    public int searchCount(String model, Query query) {
        Query q = scoped(query);
        requireConcrete(model);
        checkModel(model, "read");
        checkDomainFields(model, q.domain);
        List<Object> rule = ruleDomain(model, "read");
        Env evalEnv = sudo();
        state.beginBatch();
        try {
        List<Object> eff = q.effectiveDomain(model, reg);
        Store.CandidateSpec spec = Domain.candidateSpec(sudo(), model, eff);
        if (!rule.isEmpty()) {
            Store.CandidateSpec ruleSpec = Domain.candidateSpec(sudo(), model, rule);
            spec = spec == null || ruleSpec == null ? null : Domain.andSpecs(spec, ruleSpec);
        }
        SpatialIndex spatial = SpatialIndex.of(store, reg);
        boolean noSpatial = spatial == null
                || (Domain.spatialCandidates(spatial, model, eff) == null
                    && (rule.isEmpty() || Domain.spatialCandidates(spatial, model, rule) == null));
        if (noSpatial && spec != null) {
            Integer pushed = store.countCandidates(model, spec);
            if (pushed != null) return pushed;
        }
        CandidateResult cr = candidateRows(model, eff, rule, q, false);
            Domain.Compiled compiled = Domain.compile(evalEnv, model, eff, this);
            Domain.Compiled ruleCompiled = rule.isEmpty() ? null : Domain.compile(evalEnv, model, rule, this);
            int count = 0;
            for (int id : cr.ids)
                if (compiled.match(evalEnv, id, state.cached(model, id))
                        && (ruleCompiled == null || ruleCompiled.match(evalEnv, id)))
                    count++;
            return count;
        } finally {
            state.endBatch();
        }
    }

    /** Indexed equality candidates are a superset of domain matches; fall back to all ids. */
    private Collection<Integer> candidateIds(Store store, String model, List<Object> domain) {
        if (Domain.usesSearchMethod(reg.model(model), domain)) return store.ids(model);
        Set<Integer> candidates = Domain.candidates(store, model, domain);
        return candidates == null ? store.ids(model) : candidates;
    }

    private record CandidateResult(Collection<Integer> ids, boolean paged) {}

    /**
     * Candidate ids for a search: prefer a parameterised prefix-domain SQL pushdown
     * over loading the whole model, then fall back to the cached/whole-model path.
     * Exact domain and record-rule evaluation still runs on every candidate.
     */
    private CandidateResult candidateRows(String model, List<Object> eff,
                                          List<Object> rule, Query q, boolean allowPaging) {
        Store.CandidateSpec spec = Domain.candidateSpec(sudo(), model, eff);
        if (spec != null && !rule.isEmpty()) {
            Store.CandidateSpec ruleSpec = Domain.candidateSpec(sudo(), model, rule);
            spec = Domain.andSpecs(spec, ruleSpec);
        }
        if (spec != null) {
            List<Store.OrderBy> order = pushdownOrder(model, q);
            boolean exact = spec.exact() && order.size() == q.orderTerms().size()
                    && order.stream().allMatch((Store.OrderBy o) -> o.path().isEmpty());
            // Record rules are always evaluated again in Java; keep LIMIT off when
            // rules apply so an unexpected rule domain can never drop visible rows.
            Integer limit = allowPaging && exact && rule.isEmpty() ? q.limit : null;
            Integer offset = limit != null ? q.offset : null;
            List<Integer> pushed = store.candidateIds(model, spec, order, limit, offset);
            if (pushed != null) {
                filterSpatialCandidates(model, eff, rule, pushed);
                prefetch(model, pushed);
                return new CandidateResult(pushed, limit != null);
            }
        }
        Map<Integer, Map<String, Object>> loaded = store.getAllOfModel(model);
        if (loaded != null) {
            state.cache(model, loaded);
            List<Integer> ids = new ArrayList<>(loaded.keySet());
            filterSpatialCandidates(model, eff, rule, ids);
            return new CandidateResult(ids, false);
        }
        Collection<Integer> candidates = candidateIds(store, model, eff);
        List<Integer> ids = candidates instanceof List<Integer> l ? l : new ArrayList<>(candidates);
        filterSpatialCandidates(model, eff, rule, ids);
        prefetch(model, ids);
        return new CandidateResult(ids, false);
    }

    /** Narrows candidate ids with the spatial index; spatial leaves disable LIMIT pushdown. */
    private void filterSpatialCandidates(String model, List<Object> eff,
                                         List<Object> rule, List<Integer> ids) {
        if (ids.isEmpty()) return;
        SpatialIndex index = SpatialIndex.of(store, reg);
        Set<Integer> spatial = Domain.spatialCandidates(index, model, eff);
        if (spatial != null && !rule.isEmpty()) {
            Set<Integer> ruleSpatial = Domain.spatialCandidates(index, model, rule);
            if (ruleSpatial != null) spatial.retainAll(ruleSpatial);
        }
        if (spatial != null) ids.retainAll(spatial);
    }

    private List<Store.OrderBy> pushdownOrder(String model, Query q) {
        Model m = reg.model(model);
        List<Store.OrderBy> out = new ArrayList<>();
        for (Query.OrderTerm t : q.orderTerms()) {
            String path = t.path();
            if (path.indexOf('.') >= 0) {
                Store.OrderBy dotted = Domain.dotPathOrder(sudo(), model, path, t.desc());
                return dotted == null ? List.of() : List.of(dotted);
            }
            if ("id".equals(path)) {
                out.add(new Store.OrderBy("id", t.desc(), true));
                continue;
            }
            FieldDef f = m == null ? null : m.fields.get(path);
            if (f == null || f.type.isRelational() || (f.isComputed() && !f.store)
                    || m.proxyOf(path) != null || !f.store) return List.of();
            boolean numeric = switch (f.type) {
                case INTEGER, FLOAT, MONETARY, BOOLEAN -> true;
                case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION -> false;
                default -> false;
            };
            out.add(new Store.OrderBy(path, t.desc(), numeric));
        }
        return out;
    }

    public List<Map<String, Object>> searchRead(String model, List<Object> domain, List<String> fields) {
        return searchRead(model, Query.of().domain(domain), fields);
    }

    public List<Map<String, Object>> searchRead(String model, Query query, List<String> fields) {
        Model m = requireConcrete(model);
        checkModel(model, "read");
        Query q = withDefaultOrder(model, scoped(query));
        checkDomainFields(model, q.domain);
        List<Object> rule = ruleDomain(model, "read");
        List<String> cols = fields == null || fields.isEmpty() ? m.fieldOrder() : fields;
        Set<String> visible = enforced() ? acl.visibleFields(this, model) : null;
        List<String> allowedCols = new ArrayList<>();
        allowedCols.add("id");
        for (String f : cols) if (visible == null || visible.contains(f)) allowedCols.add(f);
        boolean[] plain = new boolean[allowedCols.size()];
        if (visible == null) {
            for (int c = 1; c < allowedCols.size(); c++) {
                String f = allowedCols.get(c);
                FieldDef fd = m.fields.get(f);
                plain[c] = fd != null && m.proxyOf(f) == null && !fd.isComputed()
                        && fd.protectMode == null
                        && !(fd.inverse != null && fd.comodel != null
                            && (fd.type == FieldType.ONE2MANY || fd.type == FieldType.MANY2MANY));
            }
        }
        Env evalEnv = sudo();
        state.beginBatch();
        try {
            List<Object> eff = q.effectiveDomain(model, reg);
            CandidateResult cr = candidateRows(model, eff, rule, q, true);
            Domain.Compiled compiled = Domain.compile(evalEnv, model, eff, this);
            Domain.Compiled ruleCompiled = rule.isEmpty() ? null : Domain.compile(evalEnv, model, rule, this);
            List<Integer> matched = new ArrayList<>();
            for (int id : cr.ids)
                if (compiled.match(evalEnv, id, state.cached(model, id))
                        && (ruleCompiled == null || ruleCompiled.match(evalEnv, id)))
                    matched.add(id);
            List<Integer> selected = (cr.paged ? q.withoutPaging() : q).select(evalEnv, model, matched);
            Map<String, Map<Integer, Object>> batchComputed =
                    precomputeVoidNonStored(m, selected, allowedCols);
            List<Map<String, Object>> out = new ArrayList<>(selected.size());
            for (int id : selected) {
                Map<String, Object> cached = state.cached(model, id);
                Map<String, Object> row = new LinkedHashMap<>(allowedCols.size() * 2);
                row.put("id", id);
                for (int c = 1; c < allowedCols.size(); c++) {
                    String f = allowedCols.get(c);
                    Map<Integer, Object> batch = batchComputed.get(f);
                    Object value = batch != null
                            ? PrecisionService.round(this, m.fields.get(f), model,
                                    batch.get(id), null, id)
                            : (plain[c]
                                    ? (cached == null ? readRaw(model, id, f) : cached.get(f))
                                    : read(model, id, f));
                    row.put(f, jodoo.core.security.MaskingService.maskField(this, model, f, value));
                }
                out.add(row);
            }
            return out;
        } finally {
            state.endBatch();
        }
    }

    public List<Map<String, Object>> readGroup(String model, Query query,
                                               List<String> groupBy, List<String> aggregates) {
        return readGroupRows(model, query, groupBy, aggregates, false);
    }

    /** Odoo formatted_read_group: read_group rows with formatted date/datetime labels. */
    public List<Map<String, Object>> formattedReadGroup(String model, Query query,
                                                        List<String> groupBy, List<String> aggregates) {
        return readGroupRows(model, query, groupBy, aggregates, true);
    }

    public List<Map<String, Object>> formattedReadGroup(String model, Object query,
                                                        List<String> groupBy, List<String> aggregates) {
        return formattedReadGroup(model, query instanceof Query q ? q : Query.of(),
                groupBy, aggregates);
    }

    /**
     * Odoo formatted_read_grouping_sets: one formatted read_group result per grouping set.
     * Grouping sets run independently and preserve the requested order.
     */
    public List<List<Map<String, Object>>> formattedReadGroupingSets(String model, Query query,
                                                                     List<List<String>> groupingSets,
                                                                     List<String> aggregates) {
        requireConcrete(model);
        if (groupingSets == null || groupingSets.isEmpty())
            throw new IllegalArgumentException("formatted_read_grouping_sets requires at least one grouping set");
        List<List<String>> sets = new ArrayList<>(groupingSets.size());
        for (List<String> set : groupingSets) {
            if (set == null)
                throw new IllegalArgumentException("formatted_read_grouping_sets grouping set must not be null");
            sets.add(List.copyOf(set));
        }
        List<List<Map<String, Object>>> out = new ArrayList<>(sets.size());
        for (List<String> set : sets)
            out.add(formattedReadGroup(model, query, set, aggregates));
        return out;
    }

    public List<List<Map<String, Object>>> formattedReadGroupingSets(String model, Object query,
                                                                     List<List<String>> groupingSets,
                                                                     List<String> aggregates) {
        return formattedReadGroupingSets(model, query instanceof Query q ? q : Query.of(),
                groupingSets, aggregates);
    }

    private List<Map<String, Object>> readGroupRows(String model, Query query,
                                                    List<String> groupBy, List<String> aggregates,
                                                    boolean formatted) {
        requireConcrete(model);
        checkModel(model, "read");
        Query q = scoped(query);
        checkDomainFields(model, q.domain);
        checkFields(model, ReadGroup.accessFields(groupBy), "read");
        List<Object> rule = ruleDomain(model, "read");
        List<Object> eff = q.effectiveDomain(model, reg);
        state.beginBatch();
        try {
            List<Map<String, Object>> rows = formatted
                    ? ReadGroup.executeFormatted(sudo(), model, q, eff, rule, groupBy, aggregates, this)
                    : ReadGroup.execute(sudo(), model, q, eff, rule, groupBy, aggregates, this);
            List<Map<String, Object>> out = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows)
                out.add(jodoo.core.security.MaskingService.maskRow(this, model, row));
            return out;
        } finally {
            state.endBatch();
        }
    }

    /** Odoo name_get legacy alias: [{id, name}] using the automatic display_name. */
    public List<Map<String, Object>> nameGet(String model, Collection<Integer> ids) {
        requireConcrete(model);
        checkModel(model, "read");
        checkRecords(model, ids, "read");
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("name", computeDisplayName(model, id));
            out.add(row);
        }
        return out;
    }

    /** Automatic Odoo 20 display_name: _compute_display_name layer or _rec_name/id fallback. */
    private String computeDisplayName(String model, int id) {
        Model m = requireModel(model);
        if (!m.methodLayers("_compute_display_name").isEmpty()) {
            Object raw;
            try {
                raw = sudo().invoke(model, List.of(id), "_compute_display_name");
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(model + "._compute_display_name failed", e);
            }
            if (raw != null) return String.valueOf(raw);
        }
        String rec = m.recName;
        if (rec != null && !"display_name".equals(rec) && m.fields.containsKey(rec)) {
            Object value = read(model, id, rec);
            if (value != null) return value.toString();
        }
        return model + "," + id;
    }

    /** Odoo name_search: ilike on _rec_names_search / _rec_name, constrained by an optional domain. */
    public List<Map<String, Object>> nameSearch(String model, String needle,
                                                List<Object> domain, int limit) {
        return nameSearch(model, needle, domain, limit, "ilike");
    }

    /** Odoo-style name_search with an allowlisted operator (ilike, like, =, =ilike). */
    public List<Map<String, Object>> nameSearch(String model, String needle,
                                                List<Object> domain, int limit, String operator) {
        String op = operator == null || operator.isBlank() ? "ilike" : operator;
        if (!List.of("ilike", "like", "=", "=ilike").contains(op))
            throw new IllegalArgumentException("unsupported name_search operator: " + op);
        requireConcrete(model);
        List<Object> base = domain == null ? new ArrayList<>() : new ArrayList<>(domain);
        if (needle != null && !needle.isBlank()) {
            List<Object> needleDomain = searchDomain(model, "_search_display_name", op, needle);
            if (!needleDomain.isEmpty()) {
                List<Object> combined = new ArrayList<>();
                if (!base.isEmpty()) {
                    combined.add("&");
                    combined.addAll(base);
                }
                combined.addAll(needleDomain);
                base = combined;
            }
        }
        Query q = Query.of().domain(base);
        if (limit > 0) q = q.limit(limit);
        return nameGet(model, search(model, q));
    }

    /** Default _search_display_name: _rec_names_search or _rec_name, falling back to id. */
    private List<Object> defaultDisplayNameDomain(Model m, String operator, Object value) {
        List<String> fields = m.recNamesSearch.isEmpty()
                ? List.of(m.recName) : m.recNamesSearch;
        List<List<Object>> leaves = new ArrayList<>();
        for (String f : fields)
            if (f != null && m.fields.containsKey(f)) leaves.add(List.of(f, operator, value));
        if (leaves.isEmpty()) {
            String fallback = m.fields.containsKey(m.recName) ? m.recName : "id";
            leaves.add(List.of(fallback, operator, value));
        }
        if (leaves.size() == 1) return new ArrayList<>(List.of(leaves.get(0)));
        List<Object> any = new ArrayList<>();
        for (int i = 1; i < leaves.size(); i++) any.add("|");
        for (List<Object> leaf : leaves) any.add(leaf);
        return any;
    }

    /** Odoo env.ref("module.xmlid"): resolves an external ID to its target record. */
    public XmlIds.Ref ref(String completeName) {
        return XmlIds.ref(this, completeName);
    }

    /** Convenience wrapper for {@link #ref(String)} returning only the target id. */
    public int refId(String completeName) {
        return XmlIds.refId(this, completeName);
    }

    public Object invoke(String model, Collection<Integer> ids, String method, Object... args) throws Exception {
        return invokeKw(model, ids, method, args == null ? List.of() : java.util.Arrays.asList(args), null);
    }

    /**
     * Invokes a model method with optional named kwargs. Non-empty kwargs are
     * forwarded only to methods declaring a trailing {@code @Kwargs} map.
     */
    public Object invokeKw(String model, Collection<Integer> ids, String method,
                           List<?> args, Map<String, Object> kw) throws Exception {
        String name = CrudMethods.canonicalName(method);
        Model m = requireConcrete(model);
        // CRUD overrides delegate their permission checks to the base ORM layer.
        if (!CrudMethods.isCanonical(name) || "onchange".equals(name)) {
            checkModel(model, "read");
            checkRecords(model, ids, "read");
        }
        boolean guardRead = "read".equals(name) && CrudMethods.overridden(m, "read");
        if (guardRead) beginReadOverride(model);
        try {
            Object[] all = args == null ? new Object[0] : args.toArray();
            if (kw != null && !kw.isEmpty()) {
                if (!m.hasKwargs(name))
                    throw new IllegalArgumentException(model + "." + name
                            + " does not accept keyword arguments: " + kw.keySet());
                Object[] next = java.util.Arrays.copyOf(all, all.length + 1);
                next[all.length] = kw;
                all = next;
            }
            return m.invoke(this, List.copyOf(ids), name, all);
        } finally {
            if (guardRead) endReadOverride(model);
        }
    }

    /** Unwraps the {@link CallContext} SPI back to the concrete ORM environment. */
    public static Env of(CallContext ctx) {
        if (ctx instanceof Env env) return env;
        throw new IllegalArgumentException("method context is not an Env: "
                + (ctx == null ? "null" : ctx.getClass().getName()));
    }

    /**
     * Typed developer facade bound to this Env (same uid, ACL, context,
     * transaction state and pinned Registry generation). Resolves the model
     * name from the static {@code _name} attribute of {@code type}.
     */
    public <T extends Record<T>> ModelSet<T> of(Class<T> type) {
        if (type == null) throw new IllegalArgumentException("model class is required");
        Class<?> raw = type;
        if (!Record.class.isAssignableFrom(raw) || raw == Record.class)
            throw new IllegalArgumentException("not a record model class: " + type.getName());
        String name = jodoo.core.model.ModelAttributes.modelName(type);
        if (name == null)
            throw new IllegalArgumentException("not a model class: " + type.getName());
        if (reg.model(name) == null)
            throw new IllegalArgumentException("model is not present in the pinned registry: " + name);
        return new ModelSet<>(this, type, name);
    }

    @Override public int uid() { return uid; }
    @Override public boolean hasAcl() { return acl != null; }
    @Override
    public void checkAccess(String model, String access) throws Exception {
        if (acl != null) acl.checkModel(this, model, access);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Integer> search(String model, Object queryOrDomain) {
        return queryOrDomain instanceof Query q ? search(model, q)
                : search(model, queryOrDomain instanceof List<?> l
                        ? (List<Object>) l : List.of());
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> searchRead(String model, Object queryOrDomain, List<String> fields) {
        return queryOrDomain instanceof Query q ? searchRead(model, q, fields)
                : searchRead(model, queryOrDomain instanceof List<?> l
                        ? (List<Object>) l : List.of(), fields);
    }

    @Override
    public List<Map<String, Object>> readGroup(String model, Object query,
                                               List<String> groupBy, List<String> aggregates) {
        return readGroup(model, query instanceof Query q ? q : Query.of(), groupBy, aggregates);
    }

    @Override
    public List<Object> searchDomain(String model, String method, String operator, Object value) {
        Model m = requireConcrete(model);
        if ("_search_display_name".equals(method) && m.methodLayers(method).isEmpty())
            return defaultDisplayNameDomain(m, operator, value);
        Object result;
        try {
            result = invoke(model, List.of(), method, operator, value);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + "." + method + " failed", e);
        }
        if (!(result instanceof List<?> list))
            throw new IllegalArgumentException("search method " + model + "." + method
                    + " must return a domain list");
        List<Object> out = new ArrayList<>(list.size());
        for (Object item : list) out.add(item);
        return out;
    }

    @Override
    public Object invokeBase(String model, List<Integer> ids, String method, Object... args) throws Exception {
        if (!CrudMethods.isCanonical(method))
            throw new IllegalStateException(model + "." + method + ": no super layer");
        return CrudMethods.invokeBase(this, model, ids, method, args);
    }

    /** Proxy fields (_inherits) are validated on their delegate model during create/write. */
    private static Set<String> localFieldNames(Model m, Collection<String> names) {
        Set<String> out = new LinkedHashSet<>();
        for (String name : names) if (m.proxyOf(name) == null) out.add(name);
        return out;
    }

    private Model requireModel(String model) {
        Model m = reg.model(model);
        if (m == null) throw new IllegalArgumentException("unknown model " + model);
        return m;
    }

    /** Abstract models (mixins) contribute metadata only and cannot hold records. */
    private Model requireConcrete(String model) {
        Model m = requireModel(model);
        if (m.abstractModel)
            throw new IllegalArgumentException("abstract model cannot hold records: " + model);
        return m;
    }

    private FieldDef requireField(String model, String field) {
        FieldDef f = requireModel(model).fields.get(field);
        if (f == null) throw new IllegalArgumentException("unknown field " + model + "." + field);
        return f;
    }

    private Object validate(FieldDef f, Object value) {
        return validate(null, f, value, null, null);
    }

    private Object validate(String model, FieldDef f, Object value,
                            Map<String, Object> row, Integer recordId) {
        if (!Values.compatible(f.type, value))
            throw new IllegalArgumentException("bad type for " + f.name + ": " + f.type);
        Object v = Values.coerce(f, value);
        if (f.type == FieldType.FLOAT || f.type == FieldType.MONETARY)
            v = PrecisionService.round(this, f, model, v, row, recordId);
        if (f.type == FieldType.SELECTION && v != null && !f.selection.contains(v.toString()))
            throw new IllegalArgumentException("invalid selection value " + v + " for " + f.name);
        if (f.type.isRelational() && v != null) {
            for (int id : Values.idsOf(v))
                if (f.comodel != null && store.get(f.comodel, id) == null)
                    throw new IllegalArgumentException("missing " + f.comodel + " record #" + id);
        }
        if (f.type == FieldType.REFERENCE && v != null) {
            String[] ref = Values.parseReference(v);
            Model refModel = reg.model(ref[0]);
            if (refModel == null || refModel.abstractModel
                    || store.get(ref[0], Integer.parseInt(ref[1])) == null)
                throw new IllegalArgumentException("missing reference target " + ref[0] + "#" + ref[1]);
        }
        return jodoo.core.security.MaskingService.protect(f, v);
    }

    private void validateRequired(String model, Map<String, Object> row) {
        if (row == null) return;
        for (FieldDef f : reg.requiredFields(model))
            if (row.get(f.name) == null)
                throw new IllegalArgumentException("missing required field " + model + "." + f.name);
    }

    private void fireAutomation(String trigger, String model, List<Integer> ids,
                                Set<String> fields) throws Exception {
        if (reg.automationHook != null && !Boolean.TRUE.equals(context.get("skip_automation")))
            reg.automationHook.run(this, trigger, model, ids, fields);
    }

    private void fireTrack(String model, Map<Integer, Map<String, Object>> before,
                           Map<Integer, Map<String, Object>> after, Set<String> changed)
            throws Exception {
        if (reg.trackHook != null && !Boolean.TRUE.equals(context.get("skip_automation")))
            reg.trackHook.onWrite(this, model, before, after, changed);
    }

    private void fireBusWrite(String model, List<Integer> ids, Set<String> changed)
            throws Exception {
        if (reg.busHook == null || Boolean.TRUE.equals(context.get("skip_automation"))) return;
        undoBus(reg.busHook.onWrite(this, model, ids, changed), reg.busHook.busModel());
    }

    /** Emits chatter bus notifications when the realtime bus is enabled; returns nothing. */
    public void notifyChatter(String model, int id, Map<String, Object> message) throws Exception {
        if (reg.busHook == null || Boolean.TRUE.equals(context.get("skip_automation"))) return;
        undoBus(reg.busHook.onChatterMessage(this, model, id, message),
                reg.busHook.busModel());
    }

    private void undoBus(List<Integer> busIds, String busModel) {
        if (busIds == null || busIds.isEmpty() || busModel == null) return;
        for (int busId : busIds) state.undo.add(() -> store.delete(busModel, busId));
    }

    /** A changed _inherits link field changes every proxy field backed by that link. */
    private Set<String> expandProxyChanges(String model, Set<String> changed) {
        Model m = reg.model(model);
        if (m == null || changed.isEmpty()) return changed;
        Set<String> out = null;
        for (String name : m.fields.keySet()) {
            String[] proxy = m.proxyOf(name);
            if (proxy == null || !changed.contains(proxy[1])) continue;
            if (out == null) out = new LinkedHashSet<>(changed);
            out.add(name);
        }
        return out == null ? changed : out;
    }

    private void queueTriggers(String model, Set<String> changed, List<Integer> ids) {
        for (String field : expandProxyChanges(model, changed)) {
            state.checks.computeIfAbsent(model + "." + field, k -> new LinkedHashSet<>()).addAll(ids);
            for (Registry.ComputedSpec spec : reg.triggersFor(model, field)) {
                for (String path : spec.depends()) {
                    if (!path.split("\\.")[0].equals(field)) continue;
                    // The changed field's owner records are the compute targets; deeper
                    // source changes arrive through cross/reverse triggers.
                    state.todo.computeIfAbsent(new Registry.FieldKey(spec.model(), spec.field()),
                            k -> new LinkedHashSet<>()).addAll(ids);
                    state.checks.computeIfAbsent(spec.model() + "." + spec.field(),
                            k -> new LinkedHashSet<>()).addAll(ids);
                }
            }
            // _inherits: a delegated field change propagates to child computes via the link.
            for (Registry.ProxyEdge pe : reg.proxyEdgesFor(model, field)) {
                List<Integer> children = new ArrayList<>();
                for (int cid : store.ids(pe.child())) {
                    List<Integer> links = Values.idsOf(read(pe.child(), cid, pe.linkField()));
                    for (int pid : links) if (ids.contains(pid)) { children.add(cid); break; }
                }
                if (children.isEmpty()) continue;
                Registry.FieldKey key = new Registry.FieldKey(pe.spec().model(), pe.spec().field());
                state.todo.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(children);
                state.checks.computeIfAbsent(pe.spec().model() + "." + pe.spec().field(),
                        k -> new LinkedHashSet<>()).addAll(children);
            }
            // Dotted m2o dependencies: a parent field change marks referencing computes.
            for (Registry.CrossTrigger ct : reg.crossTriggersFor(model, field)) {
                List<Integer> affected = ids;
                for (Registry.Link link : ct.back()) {
                    List<Integer> next = new ArrayList<>();
                    for (int oid : store.ids(link.owner())) {
                        Object v = read(link.owner(), oid, link.field());
                        if (Values.idsOf(v).stream().anyMatch(affected::contains)) next.add(oid);
                    }
                    affected = next;
                    if (affected.isEmpty()) break;
                }
                if (affected.isEmpty()) continue;
                Registry.FieldKey key = new Registry.FieldKey(ct.spec().model(), ct.spec().field());
                state.todo.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(affected);
                state.checks.computeIfAbsent(ct.spec().model() + "." + ct.spec().field(),
                        k -> new LinkedHashSet<>()).addAll(affected);
            }
        }
        // Inverse relation: a line change marks its parent's relational trigger.
        for (Registry.ReverseTrigger rt : reg.reverseTriggersFor(model)) {
            List<Integer> parents = new ArrayList<>();
            for (int id : ids) parents.addAll(Values.idsOf(read(model, id, rt.inverseField())));
            if (parents.isEmpty()) continue;
            Registry.FieldKey key = new Registry.FieldKey(rt.spec().model(), rt.spec().field());
            state.todo.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(parents);
            state.checks.computeIfAbsent(rt.spec().model() + "." + rt.spec().field(),
                    k -> new LinkedHashSet<>()).addAll(parents);
        }
    }

    public void flush() throws Exception {
        Set<String> processedConstraints = new HashSet<>();
        int guard = 0;
        while (!state.todo.isEmpty() || !state.checks.isEmpty()) {
            if (++guard > 100000) throw new IllegalStateException("flush did not converge");
            if (!state.todo.isEmpty()) {
                Registry.FieldKey key = state.todo.keySet().stream()
                        .min((a, b) -> {
                            int c = Integer.compare(reg.rankOf(a.model(), a.field()),
                                    reg.rankOf(b.model(), b.field()));
                            return c != 0 ? c : (a.model() + "." + a.field())
                                    .compareTo(b.model() + "." + b.field());
                        }).orElseThrow();
                Set<Integer> batch = state.todo.remove(key);
                FieldDef f = requireField(key.model(), key.field());
                if (!f.store) continue; // non-stored computed fields are evaluated on read
                if (f.computeMethod != null && f.computeVoid) {
                    Map<Integer, Object> computed = evaluateComputeBatch(key.model(), batch, f);
                    for (int id : batch)
                        storeComputed(key, f, id, computed.get(id));
                } else {
                    for (int id : batch)
                        storeComputed(key, f, id, evaluateCompute(key.model(), id, f));
                }
            } else {
                String key = state.checks.keySet().iterator().next();
                Set<Integer> ids = state.checks.remove(key);
                String ck = key + ":" + ids.hashCode();
                if (!processedConstraints.add(ck)) continue;
                int dot = key.lastIndexOf('.');
                String modelName = key.substring(0, dot), field = key.substring(dot + 1);
                for (Constraint c : requireModel(modelName).constraints()) {
                    if (!c.fields().contains(field)) continue;
                    sudo().invoke(modelName, ids, c.method());
                }
            }
        }
    }
    /** Validates pseudo-record values (field names, types, relations) without writing a row. */
    Map<String, Object> validatePseudoValues(String model, Map<String, Object> values) {
        Model target = requireConcrete(model);
        Map<String, Object> input = values == null ? Map.of() : values;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : input.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isBlank())
                throw new IllegalArgumentException("field name is required");
            if ("id".equals(key))
                throw new IllegalArgumentException("new record values must not contain id");
            FieldDef f = target.fields.get(key);
            if (f == null) throw new IllegalArgumentException("unknown field " + model + "." + key);
            if (f.readonly && f.isComputed()) continue;
            out.put(key, validate(model, f, e.getValue(), input, null));
        }
        return out;
    }

    private static void validateAccessMode(String mode) {
        if (!List.of("read", "write", "create", "unlink").contains(mode))
            throw new IllegalArgumentException("invalid access mode: " + mode);
    }

    private static void validateFieldAccessMode(String operation) {
        if (!List.of("read", "write", "create").contains(operation))
            throw new IllegalArgumentException("invalid field access operation: " + operation);
    }

    /** True when the caller's model and record ACL allow every id in the set for {@code mode}. */
    public boolean hasAccess(String model, Collection<Integer> ids, String mode) {
        requireConcrete(model);
        validateAccessMode(mode);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        if (enforced()) {
            try {
                acl.checkModel(this, model, mode);
            } catch (AccessError e) {
                return false;
            }
        }
        for (int id : ids) if (!hasAccess(model, id, mode)) return false;
        return true;
    }

    /** Raises {@link AccessError} when the caller's model or record ACL deny {@code mode}. */
    public void checkAccess(String model, Collection<Integer> ids, String mode) {
        requireConcrete(model);
        validateAccessMode(mode);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        if (!enforced()) return;
        acl.checkModel(this, model, mode);
        if (!ids.isEmpty()) acl.checkRecords(this, model, ids, mode);
    }

    /** True when the caller's model and field ACL allow {@code operation} on {@code field}. */
    public boolean hasFieldAccess(String model, String field, String operation) {
        validateFieldAccess(model, field, operation);
        if (!enforced()) return true;
        try {
            acl.checkModel(this, model, operation);
            acl.checkFields(this, model, List.of(field), operation);
            return true;
        } catch (AccessError e) {
            return false;
        }
    }

    /** Raises {@link AccessError} when the caller's model or field ACL deny {@code operation}. */
    public void checkFieldAccess(String model, String field, String operation) {
        validateFieldAccess(model, field, operation);
        if (!enforced()) return;
        acl.checkModel(this, model, operation);
        acl.checkFields(this, model, List.of(field), operation);
    }

    private void validateFieldAccess(String model, String field, String operation) {
        Model def = requireModel(model);
        validateFieldAccessMode(operation);
        if (field == null || field.isBlank())
            throw new IllegalArgumentException("field name is required");
        if (!"id".equals(field) && !"display_name".equals(field)
                && !def.fields.containsKey(field))
            throw new IllegalArgumentException("unknown field " + model + "." + field);
    }

    /**
     * Marks fields as modified on the given records and queues dependent stored
     * computes; returns the marked field names. Call {@link #flush()} or
     * {@link #flushRecordset} to settle the recomputation.
     */
    public Set<String> modified(String model, Collection<Integer> ids, Collection<String> fields) {
        Model def = requireConcrete(model);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        if (fields == null) throw new IllegalArgumentException("fields are required");
        Set<String> marked = new LinkedHashSet<>();
        for (Object raw : fields) {
            if (!(raw instanceof String name) || name.isBlank())
                throw new IllegalArgumentException("field name is required");
            if (!"id".equals(name) && !"display_name".equals(name)
                    && !def.fields.containsKey(name))
                throw new IllegalArgumentException("unknown field " + model + "." + name);
            marked.add(name);
        }
        if (ids.isEmpty() || marked.isEmpty()) return marked;
        if (enforced()) {
            acl.checkModel(this, model, "read");
            acl.checkFields(this, model, marked, "read");
            acl.checkRecords(this, model, ids, "read");
        }
        queueTriggers(model, marked, List.copyOf(ids));
        return marked;
    }

    /** Flushes pending computes and constraints for a model (JDM global flush boundary). */
    public void flushModel(String model) throws Exception {
        requireModel(model);
        flush();
    }

    /** Flushes pending computes and constraints for a recordset (JDM global flush boundary). */
    public void flushRecordset(String model, Collection<Integer> ids) throws Exception {
        requireModel(model);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        if (ids.isEmpty()) return;
        flush();
    }

    /** Drops cached prefetched rows for a model so the next read reloads from the store. */
    public void invalidateModel(String model) {
        requireModel(model);
        state.rows.remove(model);
        if (model.equals(state.lastModel)) {
            state.lastModel = null;
            state.lastTable = null;
        }
    }

    /** Drops cached prefetched rows for the given records. */
    public void invalidateRecordset(String model, Collection<Integer> ids) {
        requireModel(model);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        Map<Integer, Map<String, Object>> table = state.rows.get(model);
        if (table == null) return;
        for (int id : ids) table.remove(id);
    }

    /** Odoo get_metadata: per-record id, audit stamps and xmlid metadata. */
    public List<Map<String, Object>> getMetadata(String model, Collection<Integer> ids) {
        Model def = requireConcrete(model);
        if (ids == null) throw new IllegalArgumentException("ids are required");
        List<Integer> idList = new ArrayList<>();
        for (int id : ids) idList.add(id);
        if (idList.isEmpty()) return List.of();
        List<String> cols = new ArrayList<>();
        cols.add("id");
        for (String audit : List.of("create_date", "create_uid", "write_date", "write_uid"))
            if (def.fields.containsKey(audit)) cols.add(audit);
        List<Map<String, Object>> rows = read(model, idList, cols);
        boolean hasXmlIds = reg.model(XmlIds.MODEL) != null;
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < idList.size(); i++) {
            int id = idList.get(i);
            Map<String, Object> row = i < rows.size() ? rows.get(i) : Map.of();
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("id", id);
            meta.put("create_date", row.get("create_date"));
            meta.put("create_uid", row.get("create_uid"));
            meta.put("write_date", row.get("write_date"));
            meta.put("write_uid", row.get("write_uid"));
            String xmlid = null;
            boolean noupdate = false;
            if (hasXmlIds) {
                try {
                    xmlid = XmlIds.externalId(sudo(), model, id);
                    if (xmlid != null) {
                        XmlIds.Ref ref = XmlIds.find(sudo(), xmlid);
                        if (ref != null) noupdate = ref.noupdate();
                    }
                } catch (IllegalArgumentException ignored) {
                    xmlid = null;
                }
            }
            meta.put("xmlid", xmlid);
            meta.put("noupdate", noupdate);
            out.add(meta);
        }
        return out;
    }

    /** Odoo env.is_superuser: true for the SUPERUSER_ID environment. */
    public boolean isSuperuser() { return uid == SUPERUSER_ID; }

    /** Odoo env.is_system: superuser or member of base.group_system. */
    public boolean isSystem() { return isSuperuser() || hasGroup("base.group_system"); }

    /** Odoo env.is_admin: superuser or member of base.group_erp_manager. */
    public boolean isAdmin() { return isSuperuser() || hasGroup("base.group_erp_manager"); }

    /** Odoo user.has_group(group): current user membership by xmlid or numeric id. */
    public boolean hasGroup(String group) {
        if (group == null || group.isBlank()) return false;
        if (reg.model(ResDefs.RES_USERS) == null) return false;
        if (isSuperuser()) return superuserHasGroup(group);
        try {
            return GroupService.hasGroup(sudo(), uid, group);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Odoo user.has_group(group): membership for an explicit user id by xmlid. */
    public boolean hasGroup(int userId, String group) {
        if (group == null || group.isBlank()) return false;
        if (reg.model(ResDefs.RES_USERS) == null) return false;
        if (userId == SUPERUSER_ID) return superuserHasGroup(group);
        try {
            return GroupService.hasGroup(sudo(), userId, group);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean superuserHasGroup(String group) {
        try {
            XmlIds.Ref ref = ref(group);
            return ResDefs.RES_GROUPS.equals(ref.model());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Odoo env.lang: context language, then user language, then en_US. */
    public String lang() {
        Object fromContext = context.get("lang");
        if (fromContext != null && !String.valueOf(fromContext).isBlank())
            return String.valueOf(fromContext);
        String fromUser = userProperty("lang");
        return fromUser == null ? "en_US" : fromUser;
    }

    /** Odoo env.tz: context timezone, then user timezone, then UTC. */
    public String tz() {
        Object fromContext = context.get("tz");
        if (fromContext != null && !String.valueOf(fromContext).isBlank())
            return String.valueOf(fromContext);
        String fromUser = userProperty("tz");
        return fromUser == null ? "UTC" : fromUser;
    }

    private String userProperty(String field) {
        Model users = reg.model(ResDefs.RES_USERS);
        if (users == null || !users.fields.containsKey(field)) return null;
        if (uid == SUPERUSER_ID && !recordExists(ResDefs.RES_USERS, uid)) return null;
        if (!recordExists(ResDefs.RES_USERS, uid)) return null;
        Object raw = sudo().read(ResDefs.RES_USERS, uid, field);
        if (raw == null) return null;
        String value = String.valueOf(raw);
        return value.isBlank() ? null : value;
    }

    /** Odoo env.company: the first allowed company id (or the default company). */
    public int company() { return CompanyService.currentCompany(this); }

    /** Odoo env.companies: the allowed company ids in context order. */
    public List<Integer> companies() {
        List<Integer> allowed = CompanyService.allowedCompanyIds(this);
        return allowed.isEmpty() ? List.of(company()) : allowed;
    }

    /** Odoo env.execute_query: executes one parameterized SQL statement and returns rows. */
    public List<List<Object>> executeQuery(String sql, Object... params) {
        Object[] bound = params == null ? new Object[0] : params;
        String statement = Cursor.validate(sql, bound.length);
        if (readOnly && !isReadStatement(statement))
            throw new IllegalStateException("read-only call cannot execute non-read SQL statement");
        Cursor cursor = cr();
        if (cursor == null)
            throw new IllegalStateException("execute_query requires a SQL store cursor");
        try (Cursor c = cursor) {
            c.execute(sql, bound);
            return c.fetchall();
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("execute_query failed: " + e.getMessage(), e);
        }
    }

    /** Odoo env.execute_query with a list of bound parameters. */
    public List<List<Object>> executeQuery(String sql, List<Object> params) {
        return executeQuery(sql, params == null ? new Object[0] : params.toArray());
    }

    private static boolean isReadStatement(String statement) {
        String s = statement == null ? "" : statement.stripLeading();
        int i = 0;
        while (i < s.length() && Character.isLetterOrDigit(s.charAt(i))) i++;
        String verb = s.substring(0, i).toUpperCase(java.util.Locale.ROOT);
        return "SELECT".equals(verb) || "WITH".equals(verb);
    }

}
