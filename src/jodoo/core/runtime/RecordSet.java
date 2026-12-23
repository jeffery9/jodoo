package jodoo.core.runtime;

import jodoo.core.Env;
import jodoo.core.FieldDef;
import jodoo.core.Model;
import jodoo.core.Values;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Odoo-style immutable recordset: (env, model, ids). Operations that return a
 * recordset produce a new instance; write/unlink delegate to Env's undo transaction.
 */
public final class RecordSet {
    public final Env env;
    public final String model;
    public final List<Integer> ids;

    public RecordSet(Env env, String model, Collection<Integer> ids) {
        Model m = env.reg.model(model);
        if (m == null) throw new IllegalArgumentException("unknown model " + model);
        if (m.abstractModel)
            throw new IllegalArgumentException("abstract model cannot hold records: " + model);
        this.env = env;
        this.model = model;
        this.ids = List.copyOf(new LinkedHashSet<>(ids));
    }

    public static RecordSet of(Env env, String model) {
        return new RecordSet(env, model, List.of());
    }

    public static RecordSet browse(Env env, String model, Collection<Integer> ids) {
        return new RecordSet(env, model, ids);
    }

    public List<Integer> ids() { return ids; }
    public boolean isEmpty() { return ids.isEmpty(); }
    public int size() { return ids.size(); }
    public int ensureOne() {
        if (ids.size() != 1) throw new IllegalStateException("expected singleton " + model + ": " + ids);
        return ids.get(0);
    }
    public Object get(String field) {
        return ids.isEmpty() ? null : env.read(model, ids.get(0), field);
    }

    public RecordSet exists() {
        List<Integer> out = new ArrayList<>();
        for (int id : ids) if (env.store.get(model, id) != null) out.add(id);
        return new RecordSet(env, model, out);
    }

    public List<Map<String, Object>> read(String... fields) {
        List<String> cols = fields == null || fields.length == 0
                ? env.reg.model(model).fieldOrder() : List.of(fields);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", id);
            for (String f : cols) if (!f.equals("id")) row.put(f, env.read(model, id, f));
            out.add(row);
        }
        return out;
    }

    public int create(Map<String, Object> vals) throws Exception {
        return env.create(model, vals);
    }

    public boolean write(Map<String, Object> vals) throws Exception {
        if (ids.isEmpty()) return false;
        env.write(model, ids, vals);
        return true;
    }

    public boolean unlink() {
        if (ids.isEmpty()) return false;
        env.unlink(model, ids);
        return true;
    }

    public RecordSet filtered(Predicate<RecordSet> predicate) {
        List<Integer> out = new ArrayList<>();
        for (int id : ids) if (predicate.test(new RecordSet(env, model, List.of(id)))) out.add(id);
        return new RecordSet(env, model, out);
    }

    public RecordSet filteredDomain(List<Object> domain) {
        List<Integer> out = new ArrayList<>();
        for (int id : ids) if (jodoo.core.Domain.match(env, model, id, domain)) out.add(id);
        return new RecordSet(env, model, out);
    }

    public RecordSet sorted(String order) {
        return new RecordSet(env, model, Query.of().order(order).select(env, model, ids));
    }

    /** Reads one field per record; relational fields flatten to related ids. */
    public List<Object> mapped(String field) {
        FieldDef f = env.reg.model(model).fields.get(field);
        List<Object> out = new ArrayList<>();
        for (int id : ids) {
            Object v = env.read(model, id, field);
            if (f != null && f.type.isRelational()) out.addAll(Values.idsOf(v));
            else out.add(v);
        }
        return out;
    }

    public RecordSet union(RecordSet other) {
        requireSame(other);
        List<Integer> out = new ArrayList<>(ids);
        for (int id : other.ids) if (!out.contains(id)) out.add(id);
        return new RecordSet(env, model, out);
    }

    public RecordSet subtract(RecordSet other) {
        requireSame(other);
        List<Integer> out = new ArrayList<>(ids);
        out.removeAll(other.ids);
        return new RecordSet(env, model, out);
    }

    public RecordSet intersect(RecordSet other) {
        requireSame(other);
        List<Integer> out = new ArrayList<>(ids);
        out.retainAll(other.ids);
        return new RecordSet(env, model, out);
    }

    public List<Map<String, Object>> nameGet() { return env.nameGet(model, ids); }

    public List<Map<String, Object>> nameSearch(String needle, int limit) {
        return env.nameSearch(model, needle, List.of(), limit);
    }

    public RecordSet search(List<Object> domain) { return search(Query.of().domain(domain)); }

    public RecordSet search(Query query) {
        return new RecordSet(env, model, env.search(model, query));
    }

    public int searchCount(Query query) { return env.searchCount(model, query); }

    public List<Map<String, Object>> searchRead(Query query, String... fields) {
        return env.searchRead(model, query, fields == null || fields.length == 0 ? null : List.of(fields));
    }

    public List<Map<String, Object>> readGroup(Query query, List<String> groupBy, List<String> aggregates) {
        return env.readGroup(model, query, groupBy, aggregates);
    }

    public Object invoke(String method, Object... args) throws Exception {
        return env.invoke(model, ids, method, args);
    }

    private void requireSame(RecordSet other) {
        if (other == null || other.env != env || !other.model.equals(model))
            throw new IllegalArgumentException("recordset model/env mismatch");
    }
}
