package jodoo.core.res;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;
import jodoo.core.orm.PrecisionService;

import java.util.List;

/** Odoo base decimal.precision (dp) model and precision_get RPC surface. */
public final class DecimalPrecisionDefs {
    public static final String MODEL = PrecisionService.MODEL;

    private DecimalPrecisionDefs() {}

    public static List<ModelDef> defs() {
        return List.of(ModelDef.define("base", MODEL)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("digits", FieldType.INTEGER).required(true).defaultValue(2).build())
                .method("precision_get", (c, a) -> PrecisionService.getPrecision(Env.of(c.env),
                        a.length > 0 ? String.valueOf(a[0]) : null))
                .method("get_precision", (c, a) -> PrecisionService.getPrecision(Env.of(c.env),
                        a.length > 0 ? String.valueOf(a[0]) : null))
                .method("_check_digits", (c, a) -> {
                    for (int id : c.ids) {
                        Object d = Env.of(c.env).read(MODEL, id, "digits");
                        if (d == null || ((Number) d).intValue() < 0 || ((Number) d).intValue() > 18)
                            throw new IllegalArgumentException("digits out of range 0..18");
                    }
                    return true;
                })
                .constraint(List.of("digits"), "_check_digits")
                .build());
    }
}
