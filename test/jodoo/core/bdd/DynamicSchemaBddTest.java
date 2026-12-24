package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/dynamic_schema.feature. */
public class DynamicSchemaBddTest {
    @Test("Given a base runtime; when I add model x.ticket with field title; then generation is 2 and field is char")
    public void dynamicSchemaAddModelAndField() throws Exception {
        Fixtures.Runtime r = base();
        r.mgr().addModel("x.ticket", List.of(FieldDef.of("title", FieldType.CHAR).build()));
        eq(r.mgr().generation(), 2L);
        eq(r.reg().model("x.ticket").fields.get("title").type, FieldType.CHAR);
    }

    @Test("Given a partner P1; when I add integer field vip_level with default 3; then existing row is backfilled")
    public void dynamicSchemaBackfillDefaults() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        r.mgr().addFields("res.partner", List.of(
                FieldDef.of("vip_level", FieldType.INTEGER).defaultValue(3).build()));
        eq(r.mgr().generation(), 2L);
        Env.bootstrap(r.reg(), r.store());
        Env fresh = new Env(r.reg(), r.store());
        eq(fresh.read("res.partner", pid, "vip_level"), 3);
    }

    @Test("Given a base runtime; when I add model Bad Name; then invalid model name is rejected without publishing")
    public void dynamicSchemaRejectInvalidModelNameSpaces() throws Exception {
        Fixtures.Runtime r = base();
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.mgr().addModel("Bad Name", List.of(FieldDef.of("title", FieldType.CHAR).build())));
        isTrue(err.getMessage().contains("invalid model name"));
        eq(r.mgr().generation(), 1L);
    }

    @Test("Given a base runtime; when I add model 9start; then invalid model name is rejected without publishing")
    public void dynamicSchemaRejectInvalidModelNameDigit() throws Exception {
        Fixtures.Runtime r = base();
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.mgr().addModel("9start", List.of(FieldDef.of("title", FieldType.CHAR).build())));
        isTrue(err.getMessage().contains("invalid model name"));
        eq(r.mgr().generation(), 1L);
    }
}
