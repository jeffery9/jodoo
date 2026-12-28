package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.depends;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoDepends extends Record<DemoDepends> {
    public static final String _name = "demo.depends";
    public static final Field<String> name = fields.Char();
    public static final Field<Integer> qty = fields.Integer().defaultValue(1);
    public static final Field<Double> amount = fields.Float();
    public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);
    public static final Field<Double> total = fields.Float().computeMethod("_compute_total");
    public static final Field<Double> live_total =
            fields.Float().computeMethod("_compute_total").store(false);
    public static final Field<Double> double_total =
            fields.Float().computeMethod("_compute_double_total");
    public static final Field<String> label = fields.Char().computeMethod("_compute_label");
    public static int labelCalls;

    @depends({"qty", "amount"})
    public Double _compute_total() {
        Integer q = get(qty);
        Double a = get(amount);
        return (q == null ? 0 : q) * (a == null ? 0.0 : a);
    }

    @depends({"total"})
    public Double _compute_double_total() {
        Double t = get(total);
        return t == null ? 0.0 : t * 2;
    }

    @depends({"name", "partner_id.name"})
    public void _compute_label() throws Exception {
        labelCalls++;
        for (DemoDepends rec : this) {
            DemoPartner partner = rec.getMany2one(partner_id);
            String pname = partner == null ? "" : ":" + partner.get(DemoPartner.name);
            rec.set(label, rec.get(name) + pname);
        }
    }
}
