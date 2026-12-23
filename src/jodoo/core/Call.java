package jodoo.core;

import jodoo.core.orm.Env;

import java.util.List;

/** Execution context for one method chain layer; mirrors Odoo's super(). */
public final class Call {
    public final Env env;
    public final Model model;
    public final List<Integer> ids;
    final String method;
    final int depth;

    Call(Env env, Model model, List<Integer> ids, String method, int depth) {
        this.env = env;
        this.model = model;
        this.ids = List.copyOf(ids);
        this.method = method;
        this.depth = depth;
    }

    public Object get(String field) {
        return ids.isEmpty() ? null : env.read(model.name, ids.get(0), field);
    }

    public Object invokeSuper(Object... args) throws Exception {
        List<Model.Layer> chain = model.methods.get(method);
        if (depth > 0 && chain != null && depth - 1 < chain.size())
            return chain.get(depth - 1).fn.invoke(new Call(env, model, ids, method, depth - 1), args);
        // Odoo-style super() from the bottom addon layer falls through to the base ORM layer.
        if (depth == 0 && CrudMethods.isBase(method) && chain != null && !chain.isEmpty())
            return CrudMethods.invokeBase(env, model.name, ids, method, args);
        throw new IllegalStateException(model.name + "." + method + ": no super layer");
    }
}
