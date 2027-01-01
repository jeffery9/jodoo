package jodoo.addons.model_api_demo.models;

import java.util.Map;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class DemoOrder extends Record<DemoOrder> {
    public static final String _name = "demo.order";
    public static final String _rec_name = "name";
    public static final Field<String> name =
            fields.Char().required().label("Order Name");
    public static final Field<Integer> qty = fields.Integer().defaultValue(1);
    public static final Field<Double> amount = fields.Float().digits(2);
    public static final Field<Double> price =
            fields.Monetary().currencyField("currency_id");
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
    public static final Field<String> state = fields.Selection("draft", "done")
            .selectionLabel("draft", "Draft");
    public static final Field<String> note = fields.Text().translate();
    public static final Field<String> body = fields.Html();
    public static final Field<String> date = fields.Date();
    public static final Field<String> scheduled = fields.DateTime();
    public static final Field<String> blob = fields.Binary();
    public static final Field<String> avatar = fields.Image();
    public static final Field<Object> payload = fields.Json().companyDependent();
    public static final Field<String> location = fields.Geometry()
            .srid(3857).geometryType("POINT");
    public static final Field<String> reference = fields.Reference();
    public static final Field<String> secret = fields.Char()
            .mask("full", "base.group_system").protect("encrypt", "demo-key")
            .track(true);
    public static final Field<Integer> partner_id =
            fields.Many2one(DemoPartner.class).ondelete(OnDelete.RESTRICT);
    public static final Field<Integer> currency_id = fields.Many2one(DemoPartner.class);
    public static final Field<List<Integer>> line_ids =
            fields.One2many(DemoOrderLine.class, "order_id");
    public static final Field<List<Integer>> tag_ids = fields.Many2many(DemoTag.class);
    public static final Field<Double> computed =
            fields.Float().compute("qty * amount", "qty", "amount");
    public static final Field<Double> java_total =
            fields.Float().computeMethod("_compute_total", "qty", "amount");
    public static final Field<Double> java_live =
            fields.Float().computeMethod("_compute_total", "qty", "amount").store(false);
    public static final Field<Double> double_total =
            fields.Float().computeMethod("_compute_double_total", "java_total");
    public static final Field<String> summary =
            fields.Char().computeMethod("_compute_summary", "name", "qty");
    public static final Field<String> summary_live =
            fields.Char().computeMethod("_compute_summary_live", "name", "qty").store(false);
    public static int summaryLiveComputeCalls;

    public Double _compute_total() {
        Integer q = get(qty);
        Double a = get(amount);
        return (q == null ? 0 : q) * (a == null ? 0.0 : a);
    }

    public Double _compute_double_total() {
        Double total = get(java_total);
        return total == null ? 0.0 : total * 2;
    }

    public void _compute_summary() throws Exception {
        for (DemoOrder rec : this)
            rec.set(summary, rec.get(name) + ":" + rec.get(qty));
    }

    public void _compute_summary_live() throws Exception {
        summaryLiveComputeCalls++;
        for (DemoOrder rec : this)
            rec.set(summary_live, rec.get(name) + ":" + rec.get(qty));
    }

    @Constraint({"qty", "amount"})
    public void _check_amounts() throws Exception {
        Integer q = get(qty);
        if (q != null && q < 0) throw new IllegalArgumentException("qty must be non-negative");
        Double a = get(amount);
        if (a != null && a < 0) throw new IllegalArgumentException("amount must be non-negative");
    }

    public boolean action_double_qty() throws Exception {
        Integer current = get(qty);
        set(qty, current == null ? 0 : current * 2);
        return true;
    }

    public String action_confirm() throws Exception {
        return "base";
    }

    public String action_read_name() throws Exception {
        return get(name);
    }

    public static Object count_orders(Env env) {
        return env.search("demo.order", List.of()).size();
    }

    public static String echo_args(Env env, String s, int i, Integer boxed, long l,
                                   Long lbox, double d, Double dbox, boolean b,
                                   Boolean bbox, List<?> list, Map<String, Object> map,
                                   Object any) {
        return s + "|" + i + "|" + boxed + "|" + l + "|" + lbox + "|" + d + "|" + dbox
                + "|" + b + "|" + bbox + "|" + (list == null ? "null" : list.size())
                + "|" + (map == null ? "null" : map.get("k")) + "|" + any;
    }

    public String echo_varargs(Object first, Object... rest) {
        return first + "|" + rest.length + "|" + Arrays.toString(rest);
    }

    private String helper_private() { return "private"; }

    protected String helper_protected() { return "protected"; }

    String helper_package() { return "package"; }

    @Override
    public String toString() { return "DemoOrder"; }
}
