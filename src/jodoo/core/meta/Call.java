package jodoo.core.meta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution context for one method chain layer; mirrors Odoo's {@code self}
 * recordset and {@code super()} for addon method layers.
 */
public final class Call {
    public final CallContext env;
    public final Model model;
    public final List<Integer> ids;
    final String method;
    final int depth;
    private final Object[] args;
    /** Declared dispatch kind, preserved across every layer and invokeSuper call. */
    public final MethodKind kind;

    public Call(CallContext env, Model model, List<Integer> ids, String method, int depth, Object[] args) {
        this(env, model, ids, method, depth, args, MethodKind.UNDECLARED);
    }

    public Call(CallContext env, Model model, List<Integer> ids, String method, int depth,
                Object[] args, MethodKind kind) {
        this.env = env;
        this.model = model;
        this.ids = List.copyOf(ids);
        this.method = method;
        this.depth = depth;
        this.args = args == null ? new Object[0] : args.clone();
        this.kind = kind == null ? MethodKind.UNDECLARED : kind;
    }

    /** Declared dispatch kind of this layer's method chain. */
    public MethodKind kind() { return kind; }

    /** Odoo {@code self.field}: reads one field from the first record. */
    public Object get(String field) {
        assertRecordFields();
        return ids.isEmpty() ? null : env.read(model.name, ids.get(0), field);
    }

    /** Odoo {@code self.read(['name', ...])}: reads every record in the current recordset. */
    public List<Map<String, Object>> read(String... fields) {
        assertRecordFields();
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
        List<Method> chain = model.methodLayers(method);
        if (depth > 0 && depth - 1 < chain.size())
            return chain.get(depth - 1).invoke(
                    new Call(env, model, ids, method, depth - 1, args, kind), args);
        // Odoo-style super() from the bottom addon layer falls through to the base ORM layer.
        if (depth == 0 && !chain.isEmpty())
            return env.invokeBase(model.name, ids, method, args);
        throw new IllegalStateException(model.name + "." + method + ": no super layer");
    }

    private void assertRecordFields() {
        if (kind == MethodKind.MODEL)
            throw new IllegalStateException(model.name + "." + method
                    + ": model-level method cannot read self fields");
    }
}
