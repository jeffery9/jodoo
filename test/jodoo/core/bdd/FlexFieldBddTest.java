package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.FlexDefs;
import jodoo.core.orm.FlexService;
import jodoo.core.orm.FlexService.AttrSpec;
import jodoo.core.orm.FlexService.SegmentSpec;
import jodoo.core.res.CompanyService;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R32 Flex Field. */
public class FlexFieldBddTest {
    private static final String PROJECT = "doc.project";
    private static final String TASK = "doc.task";

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;

        Runtime() throws Exception {
            mgr = RegistryPresets.withResModels(List.of(
                    ModelDef.define("doc", PROJECT)
                            .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                            .build(),
                    ModelDef.define("doc", TASK)
                            .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                            .field(FieldDef.of("statutory_code", FieldType.CHAR)
                                    .companyDependent(true).build())
                            .build()));
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
        }
    }

    @Test("Given key flexfield segments; when combinations and structure revisions are created; then combinations stay immutable")
    public void keyFlexfieldCombinationAndImmutableStructureRevisions() throws Exception {
        Runtime r = new Runtime();
        int company = BddSupport.resCompany(r.root, "Alpha", BddSupport.resCurrency(r.root, "USD", "$"));
        int v1 = FlexService.defineStructure(r.root, "ACCOUNTING", "Accounting", List.of(
                new SegmentSpec("company", "integer", true, null, -1),
                new SegmentSpec("cost_center", "char", true, "list:CC1,CC2", -1),
                new SegmentSpec("account", "char", true, null, -1),
                new SegmentSpec("amount", "float", false, null, 2)));
        eq(v1, FlexService.revisionId(r.root, "ACCOUNTING", 1));
        Map<String, Object> values = Map.of("company", company, "cost_center", "CC1",
                "account", "4000", "amount", 12.345);
        int c1 = FlexService.combination(r.root, "ACCOUNTING", 1, values);
        eq(FlexService.combination(r.root, "ACCOUNTING", 1, values), c1);
        eq(FlexService.readCombination(r.root, c1).get("amount"), 12.35);
        throwsOf(IllegalArgumentException.class, () -> FlexService.combination(
                r.root, "ACCOUNTING", 1, Map.of("company", company, "cost_center", "BAD", "account", "4000")));
        throwsOf(IllegalArgumentException.class, () -> FlexService.combination(
                r.root, "ACCOUNTING", 1, Map.of("company", company, "account", "4000")));
        throwsOf(IllegalArgumentException.class, () -> r.root.write(
                FlexDefs.COMBINATION, List.of(c1), Map.of("segment_values", "{}")));

        int v2 = FlexService.defineStructureRevision(r.root, "ACCOUNTING", List.of(
                new SegmentSpec("company", "integer", true, null, -1),
                new SegmentSpec("cost_center", "char", true, "list:CC1,CC2", -1),
                new SegmentSpec("account", "char", true, null, -1),
                new SegmentSpec("product", "char", false, null, -1)));
        eq(v2, FlexService.revisionId(r.root, "ACCOUNTING", 2));
        eq(Boolean.TRUE, r.root.read(FlexDefs.REVISION, v1, "frozen"));
        eq(FlexService.readCombination(r.root, c1).get("account"), "4000");
        int c2 = FlexService.combination(r.root, "ACCOUNTING", 2,
                Map.of("company", company, "cost_center", "CC2", "account", "4000", "product", "P1"));
        isTrue(c2 != c1);
        eq(FlexService.readCombination(r.root, c2).get("product"), "P1");
    }

    @Test("Given container properties; when contexts and definitions switch; then prior buckets stay readable and restorable")
    public void descriptiveDefinitionMergeAndContextBuckets() throws Exception {
        Runtime r = new Runtime();
        int project = r.root.create(PROJECT, Map.of("name", "Atlas"));
        int task = r.root.create(TASK, Map.of("name", "Build"));
        FlexService.publishDefinition(r.root, PROJECT, project, List.of(
                new AttrSpec("priority", "selection", false, "low", "list:low,high", -1),
                new AttrSpec("budget", "float", false, 0.0, null, 2)));
        int defaultBucket = FlexService.writeProperties(r.root, PROJECT, project, TASK, task,
                "default", Map.of("budget", 100.5));
        FlexService.PropertiesView view = FlexService.readProperties(r.root, PROJECT, project,
                TASK, task, "default");
        eq(view.revision(), 1);
        eq(view.values().get("priority"), "low");
        eq(view.values().get("budget"), 100.5);
        throwsOf(IllegalArgumentException.class, () -> FlexService.writeProperties(
                r.root, PROJECT, project, TASK, task, "default", Map.of("priority", "urgent")));
        throwsOf(IllegalArgumentException.class, () -> FlexService.writeProperties(
                r.root, PROJECT, project, TASK, task, "default", Map.of("unknown", 1)));

        FlexService.writeProperties(r.root, PROJECT, project, TASK, task,
                "mobile", Map.of("priority", "high"));
        eq(FlexService.readProperties(r.root, PROJECT, project, TASK, task, "default")
                .values().get("priority"), "low");
        eq(FlexService.readProperties(r.root, PROJECT, project, TASK, task, "mobile")
                .values().get("priority"), "high");

        FlexService.publishDefinition(r.root, PROJECT, project, List.of(
                new AttrSpec("owner", "char", false, "unassigned", null, -1),
                new AttrSpec("priority", "selection", false, "low", "list:low,high", -1),
                new AttrSpec("score", "integer", false, 0, null, -1)));
        FlexService.PropertiesView switched = FlexService.readProperties(r.root, PROJECT, project,
                TASK, task, "default");
        eq(switched.revision(), 2);
        eq(switched.values().get("owner"), "unassigned");
        eq(FlexService.readPropertiesAsOf(r.root, PROJECT, project, TASK, task, 1, "default")
                .values().get("budget"), 100.5);
        eq(FlexService.readPropertiesAsOf(r.root, PROJECT, project, TASK, task, 1, "mobile")
                .values().get("priority"), "high");
        int restored = FlexService.restoreBucket(r.root, PROJECT, project, TASK, task,
                1, "default", "default");
        isTrue(restored > 0 && restored != defaultBucket);
        eq(FlexService.readProperties(r.root, PROJECT, project, TASK, task, "default")
                .values().get("priority"), "low");
        isTrue(FlexService.readPropertiesAsOf(r.root, PROJECT, project, TASK, task, 1, "default")
                .values().containsKey("budget"));
    }

    @Test("Given active property buckets; when a definition evolves; then migrations commit atomically with tombstones")
    public void atomicDefinitionEvolution() throws Exception {
        Runtime r = new Runtime();
        int project = r.root.create(PROJECT, Map.of("name", "Evolve"));
        int task1 = r.root.create(TASK, Map.of("name", "T1"));
        int task2 = r.root.create(TASK, Map.of("name", "T2"));
        FlexService.publishDefinition(r.root, PROJECT, project, List.of(
                new AttrSpec("budget", "integer", false, 0, null, -1),
                new AttrSpec("priority", "char", false, "low", null, -1)));
        FlexService.writeProperties(r.root, PROJECT, project, TASK, task1, "default",
                Map.of("budget", 42, "priority", "high"));
        FlexService.writeProperties(r.root, PROJECT, project, TASK, task2, "default",
                Map.of("budget", 7, "priority", "low"));
        long before = r.mgr.generation();
        int rev2 = FlexService.evolveDefinition(r.root, PROJECT, project, List.of(
                new AttrSpec("amount", "char", false, "", null, -1),
                new AttrSpec("priority", "char", false, "low", null, -1)),
                Map.of("budget", "amount"), Map.of("amount", "char"), List.of("priority"));
        eq(rev2, 2);
        eq(r.mgr.generation(), before);
        FlexService.PropertiesView v1 = FlexService.readProperties(r.root, PROJECT, project,
                TASK, task1, "default");
        eq(v1.values().get("amount"), "42");
        eq(v1.tombstones().get("priority"), "high");
        FlexService.PropertiesView v2 = FlexService.readProperties(r.root, PROJECT, project,
                TASK, task2, "default");
        eq(v2.values().get("amount"), "7");
        eq(v2.tombstones().get("priority"), "low");

        FlexService.writeProperties(r.root, PROJECT, project, TASK, task2, "default",
                Map.of("amount", "NOT-A-NUMBER"));
        throwsOf(IllegalArgumentException.class, () -> FlexService.evolveDefinition(
                r.root, PROJECT, project, List.of(
                        new AttrSpec("amount", "integer", true, null, null, -1)),
                Map.of(), Map.of("amount", "integer"), List.of()));
        eq(FlexService.activeRevision(r.root, PROJECT, project), 2);
        eq(FlexService.readProperties(r.root, PROJECT, project, TASK, task1, "default")
                .values().get("amount"), "42");
        eq(r.mgr.generation(), before);
    }

    @Test("Given company-dependent JSON values; when defaultGet resolves under allowed_company_ids; then company and global fallback apply")
    public void companyDependentJsonWithDefaultGet() throws Exception {
        Runtime r = new Runtime();
        int cur = BddSupport.resCurrency(r.root, "USD", "$");
        int a = BddSupport.resCompany(r.root, "Alpha", cur);
        int b = BddSupport.resCompany(r.root, "Beta", cur);
        int c = BddSupport.resCompany(r.root, "Gamma", cur);
        int group = BddSupport.resGroup(r.root, "Internal User", null);
        int admin = ResAdmin.validateAndCreate(r.root, ResDefs.RES_USERS, Map.of(
                "login", "rootadmin", "name", "Root", "company_id", a,
                "company_ids", List.of(a, b, c), "group_ids", List.of(group)));
        isTrue(admin > 0);
        int alice = BddSupport.resUser(r.root, "alice", "Alice", a, List.of(group));
        FlexService.setCompanyValue(r.root, TASK, 0, "statutory_code", 0, "GLOBAL");
        FlexService.setCompanyValue(r.root, TASK, 0, "statutory_code", a, "ALPHA");
        FlexService.setCompanyValue(r.root, TASK, 0, "statutory_code", b, "BETA");
        eq(FlexService.companyValue(new Env(r.mgr.current(), r.store, alice)
                .withContext(Map.of("allowed_company_ids", List.of(a))),
                TASK, 0, "statutory_code"), "ALPHA");
        eq(r.root.withContext(Map.of("allowed_company_ids", List.of(b)))
                .defaultGet(TASK, List.of("statutory_code")).get("statutory_code"), "BETA");
        eq(r.root.withContext(Map.of("allowed_company_ids", List.of(c)))
                .defaultGet(TASK, List.of("statutory_code")).get("statutory_code"), "GLOBAL");
        eq(r.root.withContext(Map.of("default_statutory_code", "OVERRIDE"))
                .defaultGet(TASK, List.of("statutory_code")).get("statutory_code"), "OVERRIDE");
        throwsOf(SecurityException.class, () -> FlexService.setCompanyValue(
                new Env(r.mgr.current(), r.store, alice)
                        .withContext(Map.of("allowed_company_ids", List.of(a))),
                TASK, 0, "statutory_code", b, "FORGED"));
        throwsOf(IllegalArgumentException.class, () -> FlexService.setCompanyValue(
                r.root, TASK, 0, "name", a, "NOT COMPANY DEPENDENT"));
        isTrue(CompanyService.allowedCompanyIds(r.root).contains(a));
        isTrue(FieldDef.fromMap(Map.of("name", "statutory_code", "type", "char",
                "company_dependent", true)).companyDependent);
    }

    @Test("Given an active flex definition; when invalid definitions are published; then generation and values stay unchanged")
    public void invalidDefinitionsLeaveGenerationAndValuesUnchanged() throws Exception {
        Runtime r = new Runtime();
        int project = r.root.create(PROJECT, Map.of("name", "Stable"));
        int task = r.root.create(TASK, Map.of("name", "T"));
        FlexService.publishDefinition(r.root, PROJECT, project, List.of(
                new AttrSpec("code", "char", true, "", null, -1)));
        FlexService.writeProperties(r.root, PROJECT, project, TASK, task, "default",
                Map.of("code", "KEEP"));
        long generation = r.mgr.generation();
        throwsOf(IllegalArgumentException.class, () -> FlexService.publishDefinition(
                r.root, PROJECT, project, List.of(new AttrSpec("bad", "python", false, null, null, -1))));
        throwsOf(IllegalArgumentException.class, () -> FlexService.publishDefinition(
                r.root, PROJECT, project, List.of(
                        new AttrSpec("dup", "char", false, null, null, -1),
                        new AttrSpec("dup", "integer", false, null, null, -1))));
        eq(r.mgr.generation(), generation);
        eq(FlexService.activeRevision(r.root, PROJECT, project), 1);
        eq(FlexService.readProperties(r.root, PROJECT, project, TASK, task, "default")
                .values().get("code"), "KEEP");
    }
}
