package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.store.MemoryStore;
import jodoo.core.expr.Values;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shared JDK-only model fixtures for unit tests. */
public final class Fixtures {
    private Fixtures() {}

    public record Runtime(RegistryManager mgr, Store store, Env env) {
        public Registry reg() { return mgr.current(); }
    }

    public static Runtime base() throws Exception {
        RegistryManager mgr = new RegistryManager(baseModels());
        Store store = new MemoryStore();
        return new Runtime(mgr, store, new Env(mgr.current(), store));
    }

    public static Runtime tiny() throws Exception {
        RegistryManager mgr = new RegistryManager(tinyModels());
        Store store = new MemoryStore();
        return new Runtime(mgr, store, new Env(mgr.current(), store));
    }

    /** Five-module composition: delegation, o2m, computed aggregate, super chain, constraint. */
    public static List<ModelDef> baseModels() {
        List<ModelDef> out = new ArrayList<>();
        out.add(ModelDef.define("base", "res.partner")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("email", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("vip", FieldType.BOOLEAN).defaultValue(false).build())
                .build());
        out.add(ModelDef.define("base", "res.users")
                .delegate("res.partner", "partner_id")
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner").required(true).build())
                .field(FieldDef.of("login", FieldType.CHAR).required(true).build())
                .build());
        out.add(ModelDef.define("sale", "sale.order")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "confirmed", "done").defaultValue("draft").build())
                .field(FieldDef.of("order_line_ids", FieldType.ONE2MANY)
                        .comodel("sale.order.line").inverse("order_id").build())
                .field(FieldDef.of("amount_total", FieldType.FLOAT)
                        .compute("sum(order_line_ids.subtotal)", "order_line_ids.subtotal").build())
                .method("action_confirm", (c, a) -> {
                    Env.of(c.env).write(c.model.name, c.ids, Map.of("state", "confirmed"));
                    return "confirmed";
                })
                .build());
        out.add(ModelDef.define("sale", "sale.order.line")
                .field(FieldDef.of("order_id", FieldType.MANY2ONE).comodel("sale.order").build())
                .field(FieldDef.of("product_name", FieldType.CHAR).build())
                .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("price", FieldType.FLOAT).build())
                .field(FieldDef.of("subtotal", FieldType.FLOAT)
                        .compute("qty * price", "qty", "price").build())
                .method("_check_qty", (c, a) -> {
                    for (int id : c.ids) {
                        Object q = Env.of(c.env).read("sale.order.line", id, "qty");
                        if (q != null && Values.num(q) <= 0)
                            throw new IllegalArgumentException("qty must be positive");
                    }
                    return true;
                })
                .constraint(List.of("qty"), "_check_qty")
                .build());
        out.add(ModelDef.extend("sale.order")
                .method("action_confirm", (c, a) -> c.invokeSuper(a) + "+")
                .build());
        return out;
    }

    /** Base fixtures without the minimal res.partner/res.users stubs; used by full res.* tests. */
    public static List<ModelDef> resCompatibleModels() {
        List<ModelDef> out = new ArrayList<>();
        for (ModelDef d : baseModels())
            if (!d.target().equals("res.partner") && !d.target().equals("res.users"))
                out.add(d);
        return out;
    }

    /** Minimal two-model fixture for isolated computation and rollback tests. */
    public static List<ModelDef> tinyModels() {
        return List.of(
                ModelDef.define("t", "t.item")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .field(FieldDef.of("unit", FieldType.FLOAT).defaultValue(1.0).build())
                        .field(FieldDef.of("total", FieldType.FLOAT)
                                .compute("qty * unit", "qty", "unit").build())
                        .field(FieldDef.of("double_total", FieldType.FLOAT)
                                .compute("total * 2", "total").build())
                        .method("_positive", (c, a) -> {
                            for (int id : c.ids) {
                                Object q = Env.of(c.env).read("t.item", id, "qty");
                                if (Values.num(q) < 0)
                                    throw new IllegalArgumentException("negative qty");
                            }
                            return true;
                        })
                        .constraint(List.of("qty"), "_positive")
                        .build());
    }

    public static int partner(Env env, String name) throws Exception {
        return env.create("res.partner", Map.of("name", name));
    }

    public static int order(Env env, String name, int partnerId) throws Exception {
        return env.create("sale.order", Map.of("name", name, "partner_id", partnerId));
    }
}
