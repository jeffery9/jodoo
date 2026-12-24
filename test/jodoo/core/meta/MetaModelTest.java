package jodoo.core.meta;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Meta-model (ir.model / ir.model.fields) declarations, codec, sync and evolution. */
public class MetaModelTest {
    private record Rig(RegistryManager mgr, Store store, MetaModel meta, MetaModelMutations mutations) {
        Env env() { return new Env(mgr.current(), store); }
    }

    private Rig rig(List<ModelDef> base) throws Exception {
        RegistryManager mgr = RegistryPresets.withMetaModels(base);
        Store store = new MemoryStore();
        MetaModel meta = new MetaModel(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        meta.sync();
        return new Rig(mgr, store, meta, new MetaModelMutations(meta, mgr, store));
    }

    @Test("meta model defs are composable and self-describing records")
    public void metaDefsCompose() throws Exception {
        Rig r = rig(Fixtures.tinyModels());
        for (String name : MetaModelDefs.names()) notNull(r.mgr.current().model(name));
        eq(r.mgr.current().models.size(), 5);
        Env e = r.env();
        int id = e.create(MetaModelDefs.IR_MODEL,
                Map.of("name", "x.test", "model", "x.test", "state", "manual"));
        eq(e.read(MetaModelDefs.IR_MODEL, id, "model"), "x.test");
        int fid = e.create(MetaModelDefs.IR_MODEL_FIELD,
                Map.of("name", "code", "model_id", id, "ttype", "char"));
        eq(e.read(MetaModelDefs.IR_MODEL_FIELD, fid, "comodel_id"), null);
        eq(e.read(MetaModelDefs.IR_MODEL, id, "field_ids"), List.of(fid));
        isTrue(new Env(Env.bootstrap(r.mgr.current(), r.store).reg, r.store)
                .search(MetaModelDefs.IR_MODEL, List.of()).size() >= 5);
    }

    @Test("codec round-trips a full ModelDef declaration")
    public void codecRoundTrip() {
        ModelDef def = ModelDef.define("sales", "x.asset")
                .inherit("base.mixin")
                .inherits("res.partner", "partner_id")
                .recName("code")
                .abstractModel(false)
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                        .comodel("res.partner").required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).label("Code").required(true).build())
                .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(2).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "done").defaultValue("draft").build())
                .field(FieldDef.of("lines", FieldType.ONE2MANY)
                        .comodel("x.asset.line").inverse("asset_id").ondelete("cascade").build())
                .field(FieldDef.of("total", FieldType.FLOAT)
                        .compute("qty * 3", "qty").store(false).build())
                .constraint(List.of("qty"), "_check_qty")
                .build();
        Map<Integer, String> names = Map.of(1, "x.asset", 2, "res.partner", 3, "x.asset.line");
        Map<String, Object> modelRow = MetaModelCodec.encodeModelRow(def, "manual", List.of("sales"));
        List<Map<String, Object>> fieldRows = new ArrayList<>();
        for (FieldDef f : def.fields)
            fieldRows.add(MetaModelCodec.encodeFieldRow(f, 1,
                    f.comodel == null ? null : ("res.partner".equals(f.comodel) ? 2 : 3)));
        List<Map<String, Object>> constraintRows =
                List.of(MetaModelCodec.encodeConstraintRow(1, List.of("qty"), "_check_qty"));

        ModelDef back = MetaModelCodec.decodeModelDef(modelRow, fieldRows, constraintRows, names);
        eq(back.target(), "x.asset");
        eq(back.module, "sales");
        eq(back.recName, "code");
        eq(back.inherit, List.of("base.mixin"));
        eq(back.delegates, Map.of("res.partner", "partner_id"));
        size(back.fields, 6);
        size(back.constraints, 1);
        eq(back.constraints.get(0).method(), "_check_qty");
        eq(back.fields.get(0).ondelete.name(), "SET_NULL");
        eq(back.fields.get(0).comodel, "res.partner");
        eq(back.fields.get(1).label, "Code");
        eq(back.fields.get(1).required, true);
        eq(back.fields.get(2).defaultValue, 2);
        eq(back.fields.get(3).selection, List.of("draft", "done"));
        eq(back.fields.get(4).inverse, "asset_id");
        eq(back.fields.get(4).ondelete.name(), "CASCADE");
        eq(back.fields.get(5).compute, "qty * 3");
        eq(back.fields.get(5).depends, List.of("qty"));
        isFalse(back.fields.get(5).store);
    }

    @Test("sync projects every declaration idempotently")
    public void syncIsIdempotent() throws Exception {
        Rig r = rig(Fixtures.baseModels());
        Env e = r.env();
        List<Map<String, Object>> models = e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of());
        List<Map<String, Object>> fields = e.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of());
        size(models, r.mgr.current().models.size());
        int declaredFields = r.mgr.current().defs().stream().mapToInt(d -> d.fields.size()).sum();
        size(fields, declaredFields);
        int partnerId = modelId(e, "res.partner");
        eq(modelRow(e, partnerId).get("state"), "base");
        Map<String, Object> email = fieldRow(e, partnerId, "email");
        eq(email.get("ttype"), "char");
        eq(email.get("field_description"), "email");
        r.meta.sync();
        size(e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()), models.size());
        size(e.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of()), fields.size());
    }

    @Test("defineModel from a meta record publishes a usable model in one generation")
    public void defineModel() throws Exception {
        Rig r = rig(Fixtures.baseModels());
        long gen = r.mgr.generation();
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("model", "x.asset");
        spec.put("name", "Asset");
        spec.put("rec_name", "code");
        spec.put("fields", List.of(
                Map.of("name", "code", "ttype", "char", "required", true),
                Map.of("name", "qty", "ttype", "integer", "default", 2),
                Map.of("name", "price", "ttype", "float", "default", 3.0),
                Map.of("name", "total", "ttype", "float", "compute", "qty * price",
                        "depends", List.of("qty", "price"))));
        Registry reg = r.meta.defineModel(spec);
        eq(reg.generation, gen + 1);
        eq(r.mgr.current().model("x.asset").recName, "code");
        notNull(r.mgr.current().model("x.asset").fields.get("total"));
        Env e = r.env();
        int id = e.create("x.asset", Map.of("code", "A-1"));
        numEq(e.read("x.asset", id, "total"), 6.0);
        eq(e.nameGet("x.asset", List.of(id)).get(0).get("name"), "A-1");
        eq(modelRow(e, modelId(e, "x.asset")).get("state"), "manual");
        notNull(fieldRow(e, modelId(e, "x.asset"), "total").get("compute"));
    }

    @Test("meta-model field create/write/unlink drive registry evolution")
    public void fieldMutations() throws Exception {
        Rig r = rig(Fixtures.tinyModels());
        long g = r.mgr.generation();
        Map<String, Object> field = Map.of("name", "x_note", "ttype", "char", "default", "N/A");
        r.mutations.create(MetaModelDefs.IR_MODEL_FIELD,
                Map.of("model_id", modelId(r.env(), "t.item"), "name", "x_note",
                        "ttype", "char", "default", "N/A"));
        eq(r.mgr.generation(), g + 1);
        Env e = r.env();
        int item = e.create("t.item", Map.of("name", "bolt"));
        eq(e.read("t.item", item, "x_note"), "N/A");
        int fid = fieldId(e, "t.item", "x_note");
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("required", true);
        patch.put("field_description", "Note");
        r.mutations.write(MetaModelDefs.IR_MODEL_FIELD, List.of(fid), patch);
        eq(r.mgr.generation(), g + 2);
        eq(r.mgr.current().model("t.item").fields.get("x_note").label, "Note");
        isTrue(r.mgr.current().model("t.item").fields.get("x_note").required);
        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("name", "no-note");
        missing.put("x_note", null);
        throwsOf(IllegalArgumentException.class, () -> r.env().create("t.item", missing));
        r.mutations.unlink(MetaModelDefs.IR_MODEL_FIELD, List.of(fid));
        eq(r.mgr.generation(), g + 3);
        isNull(r.mgr.current().model("t.item").fields.get("x_note"));
        eq(r.env().readRaw("t.item", item, "x_note"), "N/A");
    }

    @Test("meta-model record create/write/unlink drive model lifecycle")
    public void modelMutations() throws Exception {
        Rig r = rig(Fixtures.tinyModels());
        long g = r.mgr.generation();
        r.mutations.create(MetaModelDefs.IR_MODEL,
                Map.of("model", "x.tag", "name", "Tag", "rec_name", "label",
                        "fields", List.of(Map.of("name", "label", "ttype", "char"))));
        eq(r.mgr.generation(), g + 1);
        int id = r.env().create("x.tag", Map.of("label", "urgent"));
        eq(r.env().nameGet("x.tag", List.of(id)).get(0).get("name"), "urgent");
        int mid = modelId(r.env(), "x.tag");
        r.mutations.write(MetaModelDefs.IR_MODEL, List.of(mid), Map.of("rec_name", "label"));
        eq(r.mgr.generation(), g + 2);
        r.mutations.unlink(MetaModelDefs.IR_MODEL, List.of(mid));
        eq(r.mgr.generation(), g + 3);
        isNull(r.mgr.current().model("x.tag"));
        eq(r.env().searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()).size(),
                r.mgr.current().models.size());
    }

    @Test("reload rebuilds declarative defs from meta rows while preserving Java methods")
    public void reloadFromMetaRows() throws Exception {
        Rig r = rig(Fixtures.baseModels());
        r.meta.defineModel(Map.of("model", "x.note",
                "fields", List.of(Map.of("name", "body", "ttype", "text"))));
        long g = r.mgr.generation();
        Registry reg = r.meta.reload();
        eq(reg.generation, g + 1);
        notNull(reg.model("x.note"));
        notNull(reg.model("x.note").fields.get("body"));
        Env e = r.env();
        int id = e.create("x.note", Map.of("body", "hello"));
        eq(e.read("x.note", id, "body"), "hello");
        // Java method layers live in baseDefs and survive a meta-model reload.
        int partner = Fixtures.partner(e, "Acme");
        int order = Fixtures.order(e, "SO-1", partner);
        eq(e.invoke("sale.order", List.of(order), "action_confirm"), "confirmed+");
    }

    @Test("base declarations are protected and failed evolution rolls back")
    public void baseProtectionAndRollback() throws Exception {
        Rig r = rig(Fixtures.tinyModels());
        long g = r.mgr.generation();
        int itemId = modelId(r.env(), "t.item");
        throwsOf(IllegalArgumentException.class,
                () -> r.mutations.unlink(MetaModelDefs.IR_MODEL, List.of(itemId)));
        throwsOf(IllegalArgumentException.class,
                () -> r.mutations.unlink(MetaModelDefs.IR_MODEL_FIELD,
                        List.of(fieldId(r.env(), "t.item", "name"))));
        throwsOf(IllegalArgumentException.class,
                () -> r.mutations.create(MetaModelDefs.IR_MODEL_FIELD,
                        Map.of("model_id", itemId, "name", "broken", "ttype", "many2one",
                                "comodel_id", 9999)));
        eq(r.mgr.generation(), g);
        isNull(r.mgr.current().model("t.item").fields.get("broken"));
    }

    @Test("describe is pure and in-flight Env stays pinned to its generation")
    public void pureDescribeAndGenerationPinning() throws Exception {
        Rig r = rig(Fixtures.tinyModels());
        Env old = r.env();
        Registry before = old.reg;
        int describeSize = r.meta.describe().size();
        eq(r.env().searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()).size(),
                before.models.size());
        r.meta.defineModel(Map.of("model", "x.later",
                "fields", List.of(Map.of("name", "v", "ttype", "integer"))));
        same(old.reg, before);
        isNull(old.reg.model("x.later"));
        notNull(r.mgr.current().model("x.later"));
        isTrue(r.meta.describe().size() > describeSize);
    }

    private static int modelId(Env e, String model) {
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (model.equals(row.get("model"))) return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Map<String, Object> modelRow(Env e, int id) {
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (((Number) row.get("id")).intValue() == id) return row;
        throw new IllegalArgumentException("missing ir.model #" + id);
    }

    private static int fieldId(Env e, String model, String field) {
        return ((Number) fieldRow(e, modelId(e, model), field).get("id")).intValue();
    }

    private static Map<String, Object> fieldRow(Env e, int modelId, String field) {
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of()))
            if (((Number) row.get("model_id")).intValue() == modelId && field.equals(row.get("name")))
                return row;
        throw new IllegalArgumentException("missing ir.model.fields row: " + field);
    }

}
