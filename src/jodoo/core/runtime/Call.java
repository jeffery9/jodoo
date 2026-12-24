package jodoo.core.runtime;

import jodoo.core.meta.Model;

import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution context for one method chain layer; mirrors Odoo's {@code self}
 * recordset and {@code super()} for addon method layers.
 */
public final class Call {
    public final Env env;
    public final Model model;
    public final List<Integer> ids;
    final String method;
    final int depth;
    private final Object[] args;

    public Call(Env env, Model model, List<Integer> ids, String method, int depth, Object[] args) {
        this.env = env;
        this.model = model;
        this.ids = List.copyOf(ids);
        this.method = method;
        this.depth = depth;
        this.args = args == null ? new Object[0] : args.clone();
    }

    /** Odoo {@code self.field}: reads one field from the first record. */
    public Object get(String field) {
        return ids.isEmpty() ? null : env.read(model.name, ids.get(0), field);
    }

    /** Odoo {@code self.read(['name', ...])}: reads every record in the current recordset. */
    public List<Map<String, Object>> read(String... fields) {
        List<String> cols = fields == null || fields.length == 0
                ? model.fieldOrder() : List.of(fields);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            for (String f : cols)
                if (!"id".equals(f)) row.put(f, env.read(model.name, id, f));
            rows.add(row);
        }
        return rows;
    }

    /** Odoo {@code self.write(vals)}: writes the current recordset. */
    public boolean write(Map<String, Object> vals) throws Exception {
        env.write(model.name, ids, vals);
        return true;
    }

    /** Odoo {@code self.create(vals)}: returns the new record id. */
    public int create(Map<String, Object> vals) throws Exception {
        return env.create(model.name, vals);
    }

    /** Odoo {@code self.unlink()}: deletes the current recordset. */
    public boolean unlink() {
        env.unlink(model.name, ids);
        return true;
    }

    /** Mutable copy of the incoming create/write {@code vals} dictionary. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> vals() {
        int slot = "write".equals(method) ? 1 : 0;
        if (("create".equals(method) || "write".equals(method))
                && args.length > slot && args[slot] instanceof Map<?, ?> m)
            return new LinkedHashMap<>((Map<String, Object>) m);
        return new LinkedHashMap<>();
    }

    /** Delegates to the previous layer with modified create/write {@code vals}. */
    public Object superWith(Map<String, Object> vals) throws Exception {
        if (!"create".equals(method) && !"write".equals(method))
            throw new IllegalStateException(
                    model.name + "." + method + ": superWith requires create or write");
        int slot = "write".equals(method) ? 1 : 0;
        Object[] next = args.length > slot ? args.clone() : new Object[slot + 1];
        next[slot] = vals == null ? Map.of() : vals;
        return invokeSuper(next);
    }

    public Object invokeSuper(Object... args) throws Exception {
        List<jodoo.core.meta.Method> chain = model.methodLayers(method);
        if (depth > 0 && depth - 1 < chain.size())
            return chain.get(depth - 1).invoke(
                    new Call(env, model, ids, method, depth - 1, args), args);
        // Odoo-style super() from the bottom addon layer falls through to the base ORM layer.
        if (depth == 0 && CrudMethods.isBase(method) && chain != null && !chain.isEmpty())
            return CrudMethods.invokeBase(env, model.name, ids, method, args);
        throw new IllegalStateException(model.name + "." + method + ": no super layer");
    }
}
