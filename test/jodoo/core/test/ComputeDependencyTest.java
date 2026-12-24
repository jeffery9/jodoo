package jodoo.core.test;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.runtime.Json;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.orm.Env;
import jodoo.core.web.OnchangeService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Cross-model dotted compute dependencies, metadata and onchange evaluation. */
public class ComputeDependencyTest {

    @Test("a computed field with dotted depends settles when a parent field changes")
    public void parentFieldChangeRecomputesChild() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addField("sale.order", FieldDef.of("partner_label", FieldType.CHAR)
                .compute("partner_id.name", "partner_id.name").build());
        Env env = Env.bootstrap(rt.mgr().current(), rt.store());
        int p = Fixtures.partner(env, "Acme");
        int o = Fixtures.order(env, "SO-1", p);
        eq(env.read("sale.order", o, "partner_label"), "Acme");

        env.write("res.partner", List.of(p), Map.of("name", "Acme Renamed"));
        eq(env.read("sale.order", o, "partner_label"), "Acme Renamed");
        eq(env.readRaw("sale.order", o, "partner_label"), "Acme Renamed");
    }

    @Test("computed field metadata exposes compute, store and depends")
    public void computedFieldMetadata() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addField("sale.order", FieldDef.of("partner_label", FieldType.CHAR)
                .compute("partner_id.name", "partner_id.name").store(false).build());
        Map<String, Object> meta = ModelIntrospector.fieldsGet(rt.mgr().current(), "sale.order");
        Map<String, Object> label = Json.object(Json.stringify(meta.get("partner_label")));
        eq(label.get("compute"), true);
        eq(label.get("store"), false);
        eq(label.get("readonly"), true);
        eq(label.get("depends"), List.of("partner_id.name"));
    }

    @Test("onchange recomputes dotted dependencies without persisting values")
    public void onchangeDottedDepends() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addField("sale.order", FieldDef.of("partner_label", FieldType.CHAR)
                .compute("partner_id.name", "partner_id.name").build());
        Env env = Env.bootstrap(rt.mgr().current(), rt.store());
        int p = Fixtures.partner(env, "Beta");
        OnchangeService onchange = new OnchangeService(rt.mgr(), rt.store(), null);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", -1);
        values.put("partner_id", p);
        Map<String, Object> result = onchange.evaluate(env, "sale.order", values, "partner_id", Map.of());
        Map<String, Object> computed = Json.object(Json.stringify(result.get("value")));
        eq(computed.get("partner_label"), "Beta");
        eq(rt.store().ids("sale.order"), List.of());
    }

    @Test("onchange recomputes stale stored computed fields sent with unsaved form values")
    public void onchangeOverwritesStaleComputedValue() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addField("sale.order", FieldDef.of("partner_label", FieldType.CHAR)
                .compute("partner_id.name", "partner_id.name").store(true).build());
        Env env = Env.bootstrap(rt.mgr().current(), rt.store());
        int p = Fixtures.partner(env, "Gamma");
        OnchangeService onchange = new OnchangeService(rt.mgr(), rt.store(), null);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", -1);
        values.put("partner_id", p);
        values.put("partner_label", "Stale");
        Map<String, Object> result = onchange.evaluate(env, "sale.order", values, "partner_id", Map.of());
        Map<String, Object> computed = Json.object(Json.stringify(result.get("value")));
        eq(computed.get("partner_label"), "Gamma");

        // Existing stored computed rows must not trigger bootstrap writes to the read-only overlay.
        int order = Fixtures.order(env, "SO-GAMMA", p);
        eq(env.read("sale.order", order, "partner_label"), "Gamma");
        Map<String, Object> second = onchange.evaluate(env, "sale.order", values, "partner_id", Map.of());
        eq(Json.object(Json.stringify(second.get("value"))).get("partner_label"), "Gamma");
    }

    @Test("setCompute preserves the store flag of an existing field")
    public void setComputePreservesStoreFlag() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addField("sale.order", FieldDef.of("x_live", FieldType.CHAR).store(false).build());
        rt.mgr().setCompute("sale.order", "x_live", "name", "name");
        eq(rt.mgr().current().model("sale.order").fields.get("x_live").store, false);
    }
}
