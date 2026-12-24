package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Full dynamic model/field creation: validation, atomicity, defaults, relations and introspection. */
public class DynamicSchemaTest {
    private Fixtures.Runtime rt;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
    }

    @Test("addModel with a field list creates a usable model in one generation")
    public void addModelWithFields() throws Exception {
        Registry reg = rt.mgr().addModel("x.ticket", List.of(
                FieldDef.of("x_title", FieldType.CHAR).required(true).build(),
                FieldDef.of("x_priority", FieldType.INTEGER).defaultValue(3).build(),
                FieldDef.of("x_state", FieldType.SELECTION).selection("open", "closed")
                        .defaultValue("open").build()
        ));
        eq(reg.generation, 2L);
        eq(rt.mgr().generation(), 2L);
        isTrue(reg.model("x.ticket").methodNames().isEmpty());
        Env env = new Env(reg, rt.store());
        int id = env.create("x.ticket", Map.of("x_title", "Issue"));
        eq(env.read("x.ticket", id, "x_priority"), 3);
        eq(env.read("x.ticket", id, "x_state"), "open");
        eq(env.search("x.ticket", List.of(List.of("x_title", "=", "Issue"))), List.of(id));
    }

    @Test("duplicate and malformed model names are rejected without advancing generation")
    public void modelNameValidation() {
        throwsOf(IllegalArgumentException.class, () -> rt.mgr().addModel("res.partner", List.of()));
        throwsOf(IllegalArgumentException.class, () -> rt.mgr().addModel("X.Bad", List.of()));
        throwsOf(IllegalArgumentException.class, () -> rt.mgr().addModel("1bad", List.of()));
        throwsOf(IllegalArgumentException.class, () -> rt.mgr().addModel(null, List.of()));
        eq(rt.mgr().generation(), 1L);
        eq(rt.reg().models.size(), 4);
    }

    @Test("addField rejects unknown models instead of silently creating them")
    public void addFieldUnknownModel() {
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().addField("ghost", FieldDef.of("x_v", FieldType.CHAR).build()));
        isNull(rt.reg().model("ghost"));
        eq(rt.mgr().generation(), 1L);
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().addFields("ghost", List.of(FieldDef.of("x_v", FieldType.CHAR).build())));
        eq(rt.mgr().generation(), 1L);
    }

    @Test("addFields publishes several fields atomically in one generation")
    public void addFieldsAtomic() {
        Registry reg = rt.mgr().addFields("res.partner", List.of(
                FieldDef.of("x_score", FieldType.INTEGER).defaultValue(0).build(),
                FieldDef.of("x_note", FieldType.TEXT).build()
        ));
        eq(reg.generation, 2L);
        isTrue(reg.model("res.partner").fields.containsKey("x_score"));
        isTrue(reg.model("res.partner").fields.containsKey("x_note"));

        throwsOf(IllegalArgumentException.class, () -> rt.mgr().addFields("res.partner", List.of(
                FieldDef.of("x_new", FieldType.CHAR).build(),
                FieldDef.of("x_score", FieldType.CHAR).build()
        )));
        eq(rt.mgr().generation(), 2L);
        isFalse(rt.reg().model("res.partner").fields.containsKey("x_new"));
        isTrue(rt.reg().model("res.partner").fields.get("x_score").type == FieldType.INTEGER);
    }

    @Test("bootstrap backfills new field defaults on existing rows")
    public void backfillDefaults() throws Exception {
        int p1 = Fixtures.partner(rt.env(), "Acme");
        int p2 = Fixtures.partner(rt.env(), "Beta");
        rt.mgr().addField("res.partner", FieldDef.of("x_level", FieldType.INTEGER).defaultValue(5).build());
        Env raw = new Env(rt.reg(), rt.store());
        isNull(raw.read("res.partner", p1, "x_level"));
        raw.write("res.partner", List.of(p2), Map.of("x_level", 9));
        Env boot = Env.bootstrap(rt.reg(), rt.store());
        eq(boot.read("res.partner", p1, "x_level"), 5);
        eq(boot.read("res.partner", p2, "x_level"), 9);
        // Idempotent on a second bootstrap.
        Env again = Env.bootstrap(rt.reg(), rt.store());
        eq(again.read("res.partner", p1, "x_level"), 5);
    }

    @Test("dynamic relational fields work with inverse reads and dot-path domains")
    public void dynamicRelations() throws Exception {
        rt.mgr().addModel("x.ticket", List.of(
                FieldDef.of("x_title", FieldType.CHAR).required(true).build(),
                FieldDef.of("x_partner_id", FieldType.MANY2ONE)
                        .comodel("res.partner").inverse("x_ticket_ids").build()
        ));
        rt.mgr().addField("res.partner", FieldDef.of("x_ticket_ids", FieldType.ONE2MANY)
                .comodel("x.ticket").inverse("x_partner_id").build());
        Env env = new Env(rt.reg(), rt.store());
        int p = Fixtures.partner(env, "Acme");
        int t = env.create("x.ticket", Map.of("x_title", "Broken", "x_partner_id", p));
        eq(env.read("x.ticket", t, "x_partner_id"), p);
        eq(env.read("res.partner", p, "x_ticket_ids"), List.of(t));
        eq(env.search("res.partner", List.of(List.of("x_ticket_ids.x_title", "=", "Broken"))), List.of(p));
    }

    @Test("dynamic computed field arrives with expression and depends")
    public void dynamicCompute() throws Exception {
        rt.mgr().addField("res.partner", FieldDef.of("x_double_vip", FieldType.BOOLEAN)
                .compute("if(vip, true, false)", "vip").build());
        Env env = new Env(rt.reg(), rt.store());
        int p = env.create("res.partner", Map.of("name", "Acme", "vip", true));
        eq(env.read("res.partner", p, "x_double_vip"), Boolean.TRUE);
        env.write("res.partner", List.of(p), Map.of("vip", false));
        eq(env.read("res.partner", p, "x_double_vip"), Boolean.FALSE);
    }

    @Test("field default values are coerced to the declared field type")
    public void defaultCoercion() throws Exception {
        rt.mgr().addField("res.partner", FieldDef.of("x_rate", FieldType.FLOAT).defaultValue(3).build());
        Env env = new Env(rt.reg(), rt.store());
        int p = env.create("res.partner", Map.of("name", "Acme"));
        eq(env.read("res.partner", p, "x_rate"), 3.0);
    }
}
