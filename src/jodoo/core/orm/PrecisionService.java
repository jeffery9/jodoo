package jodoo.core.orm;

import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Odoo decimal.precision (dp) resolution and half-up numeric rounding. */
public final class PrecisionService {
    public static final String MODEL = "decimal.precision";
    /** Odoo base decimal.precision data used when no record overrides the name. */
    public static final Map<String, Integer> DEFAULTS = Map.of(
            "Product Price", 2, "Product Unit of Measure", 3, "Account", 2,
            "Currency", 2, "Stock", 3, "Time", 2, "Payments", 2);

    private PrecisionService() {}

    /** Resolves a named precision from decimal.precision rows, falling back to Odoo base defaults. */
    public static int getPrecision(Env env, String name) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("decimal precision name is required");
        if (env.reg.model(MODEL) != null) {
            List<Integer> ids = env.search(MODEL,
                    Query.of().domain(List.of(List.of("name", "=", name))).activeTest(false));
            if (!ids.isEmpty()) {
                Object digits = env.read(MODEL, ids.get(0), "digits");
                if (digits instanceof Number n) return checkDigits(n.intValue());
            }
        }
        Integer fallback = DEFAULTS.get(name);
        if (fallback != null) return fallback;
        throw new IllegalArgumentException("unknown decimal precision: " + name);
    }

    /** Resolves the decimal scale for a numeric field: named precision, inline digits or currency. */
    public static int resolve(Env env, FieldDef f, String model, Map<String, Object> row, Integer id) {
        if (f.precision != null) return getPrecision(env, f.precision);
        if (f.digits >= 0) return f.digits;
        if (f.type == FieldType.MONETARY) {
            String currencyField = f.currencyField != null ? f.currencyField : "currency_id";
            Object cid = row != null ? row.get(currencyField) : null;
            if (cid == null && id != null && model != null && env.reg.model(model) != null
                    && env.reg.model(model).fields.containsKey(currencyField))
                cid = env.read(model, id, currencyField);
            if (cid != null && env.reg.model("res.currency") != null) {
                int currencyId = Values.idsOf(cid).stream().findFirst().orElse(-1);
                if (currencyId > 0) {
                    Map<String, Object> currency = env.store.get("res.currency", currencyId);
                    if (currency != null) {
                        Object dp = currency.get("decimal_places");
                        if (dp instanceof Number n) return checkDigits(n.intValue());
                        Object rounding = currency.get("rounding");
                        if (rounding instanceof Number n && n.doubleValue() > 0) {
                            int scale = new BigDecimal(String.valueOf(n)).stripTrailingZeros().scale();
                            if (scale >= 0) return checkDigits(Math.min(scale, 18));
                        }
                    }
                }
            }
            return getPrecision(env, "Currency");
        }
        return -1;
    }

    /** Rounds a numeric value using the field's resolved Odoo precision, half-up. */
    public static Object round(Env env, FieldDef f, String model, Object value,
                               Map<String, Object> row, Integer id) {
        if (value == null) return null;
        int digits = resolve(env, f, model, row, id);
        return digits < 0 ? value : Values.round(((Number) value).doubleValue(), digits);
    }

    private static int checkDigits(int digits) {
        if (digits < 0 || digits > 18)
            throw new IllegalArgumentException("digits out of range 0..18: " + digits);
        return digits;
    }
}
