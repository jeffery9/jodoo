package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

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

    @Test("Given a base runtime; when I add a mixin x.tagged and apply it to res.partner; "
            + "then unaffected models keep their composed instances and the new generation matches a full compose")
    public void dynamicSchemaIncrementalComposeEquivalence() throws Exception {
        Fixtures.Runtime r = base();
        Registry before = r.reg();
        r.mgr().addMixin("x.tagged", List.of(FieldDef.of("tag", FieldType.CHAR).build()));
        Registry withMixin = r.reg();
        isTrue(withMixin.model("res.partner") == before.model("res.partner"));

        Registry after = r.mgr().applyMixin("res.partner", "x.tagged");
        eq(after.generation, 3L);
        isTrue(after.model("sale.order") == before.model("sale.order"));
        isTrue(after.model("sale.order.line") == before.model("sale.order.line"));
        isTrue(after.model("res.partner") != before.model("res.partner"));
        isTrue(after.model("res.users") != before.model("res.users"));
        isTrue(after.model("res.partner").mixins().contains("x.tagged"));
        isTrue(after.model("res.users").isProxyField("tag"));

        Registry full = Registry.compose(after.generation, after.defs(), after.serverActions);
        eq(after.models.size(), full.models.size());
        for (String name : full.models.keySet()) {
            Model a = after.model(name), f = full.model(name);
            isTrue(a != null);
            eq(a.fields.keySet(), f.fields.keySet());
            eq(a.methodNames(), f.methodNames());
            eq(a.inheritChain(), f.inheritChain());
            eq(a.delegates(), f.delegates());
            eq(a.mixins(), f.mixins());
            for (String field : f.fields.keySet())
                eq(a.isProxyField(field), f.isProxyField(field));
            eq(a.recName, f.recName);
            eq(a.recNamesSearch, f.recNamesSearch);
            eq(after.requiredFields(name).size(), full.requiredFields(name).size());
            eq(after.incomingReferences(name).size(), full.incomingReferences(name).size());
            for (int i = 0; i < full.incomingReferences(name).size(); i++) {
                eq(after.incomingReferences(name).get(i).model(),
                        full.incomingReferences(name).get(i).model());
                eq(after.incomingReferences(name).get(i).field().name,
                        full.incomingReferences(name).get(i).field().name);
            }
            eq(after.rankOf(name, "tag"), full.rankOf(name, "tag"));
            eq(after.triggersFor(name, "qty"), full.triggersFor(name, "qty"));
            eq(after.reverseTriggersFor(name), full.reverseTriggersFor(name));
            eq(after.proxyEdgesFor(name, "tag"), full.proxyEdgesFor(name, "tag"));
            eq(after.crossTriggersFor(name, "tag"), full.crossTriggersFor(name, "tag"));
        }
        Env.bootstrap(after, r.store());
        Env fresh = new Env(after, r.store());
        int pid = fresh.create("res.partner", Map.of("name", "Tagged", "tag", "gold"));
        eq(fresh.read("res.partner", pid, "tag"), "gold");
    }
}
