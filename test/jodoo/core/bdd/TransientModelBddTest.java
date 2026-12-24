package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelCodec;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R17 TransientModel declaration, ACL and vacuum. */
public class TransientModelBddTest {
    private static final String WIZARD = "dp.wizard";
    private static final String LINE = "dp.wizard.line";
    private static final long NOW = Instant.parse("2026-12-24T12:00:00Z").toEpochMilli();

    private static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>(Fixtures.baseModels());
        out.add(ModelDef.define("test", WIZARD)
                .transientModel(true).transientMaxHours(2).transientMaxCount(3)
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("line_ids", FieldType.ONE2MANY)
                        .comodel(LINE).inverse("wizard_id").build())
                .build());
        out.add(ModelDef.define("test", LINE)
                .field(FieldDef.of("wizard_id", FieldType.MANY2ONE)
                        .comodel(WIZARD).ondelete("cascade").build())
                .build());
        return out;
    }

    private static Fixtures.Runtime runtime() {
        RegistryManager mgr = RegistryPresets.withMetaModels(defs());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static int wizard(Env env, String name, long createdAt) throws Exception {
        return env.create(WIZARD, Map.of("name", name,
                "create_date", Instant.ofEpochMilli(createdAt).toString()));
    }

    @Test("Given a _transient declaration; then meta-model projection, create_date and _transient_vacuum are present")
    public void transientDeclarationAndMetaProjection() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        isTrue(env.reg.model(WIZARD).transientModel);
        eq(env.reg.model(WIZARD).transientMaxHours, 2);
        eq(env.reg.model(WIZARD).transientMaxCount, 3);
        isFalse(env.reg.model("res.partner").transientModel);
        notNull(env.reg.model(WIZARD).fields.get("create_date"));
        isTrue(env.reg.model(WIZARD).methodNames().contains("_transient_vacuum"));

        Map<String, Object> projected = ModelIntrospector.models(r.mgr());
        @SuppressWarnings("unchecked")
        Map<String, Object> models = (Map<String, Object>) projected.get("models");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) models.get(WIZARD);
        eq(meta.get("transient"), true);

        Map<String, Object> row = MetaModelCodec.encodeModelRow(
                ModelDef.define("test", WIZARD).transientModel(true).build(), "base", List.of("test"));
        eq(row.get("transient"), true);
        ModelDef decoded = MetaModelCodec.decodeModelDef(row, List.of(), List.of(), Map.of());
        isTrue(decoded.transientModel);
        eq((int) env.invoke(WIZARD, List.of(), "_transient_vacuum"), 0);
    }

    @Test("Given aged transient rows and cascading lines; when vacuum runs; then age and count limits delete through Env.unlink")
    public void ageAndCountVacuumPropagatesCascade() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int old = wizard(env, "Old", NOW - 3 * 3_600_000L);
        int mid = wizard(env, "Mid", NOW - 1 * 3_600_000L);
        int recent1 = wizard(env, "R1", NOW - 30 * 60_000L);
        int recent2 = wizard(env, "R2", NOW - 20 * 60_000L);
        int recent3 = wizard(env, "R3", NOW - 10 * 60_000L);
        int line = env.create(LINE, Map.of("wizard_id", old));
        int partner = Fixtures.partner(env, "Untouched");

        // Age (old) and count (mid, the oldest of the remaining four) both apply in one vacuum.
        eq(env.transientVacuum(WIZARD, NOW), 2);
        isNull(env.store.get(WIZARD, old));
        isNull(env.store.get(LINE, line));
        eq(env.read("res.partner", partner, "name"), "Untouched");
        throwsOf(IllegalArgumentException.class, () -> env.transientVacuum("res.partner", NOW));

        eq(env.ids(WIZARD).stream().sorted().toList(), List.of(recent1, recent2, recent3));
        eq(env.transientVacuum(WIZARD, NOW), 0);
    }

    @Test("Given a failing vacuum transaction; then all transient deletions roll back")
    public void failedVacuumRollsBack() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int old = wizard(env, "Old", NOW - 5 * 3_600_000L);
        int line = env.create(LINE, Map.of("wizard_id", old));
        throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
            eq(env.transientVacuum(WIZARD, NOW), 1);
            throw new IllegalStateException("abort");
        }));
        eq(env.read(WIZARD, old, "name"), "Old");
        eq(env.read(LINE, line, "wizard_id"), old);
    }

    @Test("Given ir.rule for transient models; then record rules are explicitly skipped while model ACL stays active")
    public void transientRelaxedRecordRules() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int id = wizard(env, "Wizard", NOW);
        eq(env.read(WIZARD, id, "name"), "Wizard");
        // AclService.ruleDomain explicitly returns no record rules for transient models.
        jodoo.core.ir.AclService acl = new jodoo.core.ir.AclService();
        eq(acl.ruleDomain(env, WIZARD, "read"), List.of());
        isTrue(acl.visibleFields(env, WIZARD).contains("name"));
    }
}
