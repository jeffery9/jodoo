package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AutomationDefs;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.CsvService;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R29 CSV import/export and base.automation. */
public class ImportAutomationBddTest {
    private static final String DOC = "doc.item";
    private static final String LOG = "doc.log";
    private static final String SECRET = "doc.secret";

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;

        Runtime() throws Exception {
            List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
            defs.add(docModel());
            defs.add(ModelDef.define("doc", LOG)
                    .field(FieldDef.of("name", FieldType.CHAR).build()).build());
            defs.add(ModelDef.define("doc", SECRET)
                    .field(FieldDef.of("name", FieldType.CHAR).build())
                    .field(FieldDef.of("secret", FieldType.CHAR).groups("base.group_system").build())
                    .build());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
        }
    }

    private static ModelDef docModel() {
        return ModelDef.define("doc", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("amount", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("flag", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("touched", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("f1", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("f2", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("f3", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("f4", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("f5", FieldType.BOOLEAN).defaultValue(false).build())
                .method("mark_automated", (c, a) -> {
                    Env.of(c.env).write(DOC, c.ids, Map.of("flag", true));
                    return c.ids.size();
                })
                .method("bump", (c, a) -> {
                    Env.of(c.env).write(DOC, c.ids, Map.of("touched", true));
                    return c.ids.size();
                })
                .method("log_unlink", (c, a) -> {
                    Env.of(c.env).create(LOG, Map.of("name", "deleted:" + c.ids));
                    return 1;
                })
                .method("recursive", (c, a) -> {
                    Env.of(c.env).write(DOC, c.ids, Map.of("flag", true));
                    return 1;
                })
                .method("step1", (c, a) -> { Env.of(c.env).write(DOC, c.ids, Map.of("f1", true)); return 1; })
                .method("step2", (c, a) -> { Env.of(c.env).write(DOC, c.ids, Map.of("f2", true)); return 1; })
                .method("step3", (c, a) -> { Env.of(c.env).write(DOC, c.ids, Map.of("f3", true)); return 1; })
                .method("step4", (c, a) -> { Env.of(c.env).write(DOC, c.ids, Map.of("f4", true)); return 1; })
                .method("step5", (c, a) -> { Env.of(c.env).write(DOC, c.ids, Map.of("f5", true)); return 1; })
                .method("write_secret", (c, a) -> {
                    Env.of(c.env).create(SECRET, Map.of("name", "s", "secret", "classified"));
                    return 1;
                })
                .build();
    }

    private static int action(Env env, String name, String method) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", name, "state", "object", "model_name", DOC,
                "method", method, "model_id", BddSupport.modelId(env, DOC)));
    }

    private static int rule(Env env, String name, String trigger, String fields, int actionId) throws Exception {
        return env.create(AutomationDefs.MODEL, Map.of(
                "name", name, "model_id", BddSupport.modelId(env, DOC),
                "trigger", trigger, "trigger_field_ids", fields,
                "action_id", actionId, "active", true));
    }

    @Test("Given a model with char, integer and boolean fields; when I import a CSV with quoted values and xmlids; then values and xmlids are created and re-import updates by xmlid")
    public void csvRoundTripWithXmlidAndQuotedFields() throws Exception {
        Runtime r = new Runtime();
        String csv = ".id,name,amount,active\r\n"
                + "demo.first,\"Alpha, Inc\",12,true\r\n"
                + "demo.second,Beta,7,false\r\n";
        CsvService.ImportResult res = CsvService.importCsv(r.root, DOC, csv, ',', false);
        eq(res.created(), 2);
        eq(res.updated(), 0);
        eq(res.errors(), List.of());
        int first = XmlIds.refId(r.root, "demo.first");
        eq(r.root.read(DOC, first, "name"), "Alpha, Inc");
        eq(r.root.read(DOC, first, "amount"), 12);
        eq(r.root.read(DOC, first, "active"), true);
        eq(XmlIds.refId(r.root, "demo.second"), first + 1);

        String exported = CsvService.exportCsv(r.root, DOC, List.of(first), List.of("name", "amount"), ',');
        List<List<String>> rows = CsvService.parse(exported, ',');
        eq(rows.get(0), List.of("id", "name", "amount"));
        eq(rows.get(1), List.of(String.valueOf(first), "Alpha, Inc", "12"));

        String update = ".id,name,amount\r\ndemo.first,\"Alpha, Updated\",99\r\n";
        CsvService.ImportResult upd = CsvService.importCsv(r.root, DOC, update, ',', false);
        eq(upd.created(), 0);
        eq(upd.updated(), 1);
        eq(r.root.read(DOC, first, "name"), "Alpha, Updated");
        eq(r.root.read(DOC, first, "amount"), 99);
        eq(r.store.ids(DOC).size(), 2);
    }

    @Test("Given a model with char, integer and boolean fields; when I dry-run or import invalid rows; then every write is rolled back")
    public void csvDryRunAndErrorsRollBack() throws Exception {
        Runtime r = new Runtime();
        String csv = "name,amount\r\nAlpha,1\r\nBeta,2\r\n";
        CsvService.ImportResult dry = CsvService.importCsv(r.root, DOC, csv, ',', true);
        eq(dry.created(), 2);
        eq(r.store.ids(DOC).size(), 0);

        String bad = "name,amount\r\nAlpha,1\r\n,nope\r\n";
        CsvService.ImportResult failed = CsvService.importCsv(r.root, DOC, bad, ',', false);
        eq(failed.created(), 1);
        eq(failed.ok(), false);
        size(failed.errors(), 1);
        isTrue(failed.errors().get(0).contains("row 3"), String.valueOf(failed.errors()));
        eq(r.store.ids(DOC).size(), 0);
    }

    @Test("Given automation rules for create, write and unlink; when records change; then only matching rules fire and skip_automation bypasses them")
    public void automationTriggersAndFieldFiltering() throws Exception {
        Runtime r = new Runtime();
        int createAction = action(r.root, "on create", "mark_automated");
        int writeAction = action(r.root, "on amount", "bump");
        int unlinkAction = action(r.root, "on unlink", "log_unlink");
        rule(r.root, "created", "on_create", "", createAction);
        rule(r.root, "amount changed", "on_write", "amount", writeAction);
        rule(r.root, "deleted", "on_unlink", "", unlinkAction);

        int id = r.root.create(DOC, Map.of("name", "A", "amount", 1));
        eq(r.root.read(DOC, id, "flag"), true);
        eq(r.root.read(DOC, id, "touched"), false);
        r.root.write(DOC, List.of(id), Map.of("name", "A2"));
        eq(r.root.read(DOC, id, "touched"), false);
        r.root.write(DOC, List.of(id), Map.of("amount", 2));
        eq(r.root.read(DOC, id, "touched"), true);

        int skipped = r.root.withContext(Map.of("skip_automation", true))
                .create(DOC, Map.of("name", "B", "amount", 3));
        eq(r.root.read(DOC, skipped, "flag"), false);
        r.root.unlink(DOC, List.of(id));
        eq(r.store.ids(LOG).size(), 1);
        eq(r.root.read(LOG, r.store.ids(LOG).get(0), "name"), "deleted:[" + id + "]");
    }

    @Test("Given a cyclic automation rule; when it fires; then the active-action guard prevents infinite recursion")
    public void automationCycleIsPrevented() throws Exception {
        Runtime r = new Runtime();
        rule(r.root, "recursive", "on_create_or_write", "",
                action(r.root, "recursive", "recursive"));
        int id = r.root.create(DOC, Map.of("name", "Loop"));
        eq(r.root.read(DOC, id, "flag"), true);
        eq(r.store.ids(DOC).size(), 1);
    }

    @Test("Given a chain of distinct automation rules; when the recursion bound is exceeded; then an error is raised and the originating write rolls back")
    public void automationRecursionBound() throws Exception {
        Runtime r = new Runtime();
        String[] watches = {"flag", "f1", "f2", "f3", "f4"};
        String[] methods = {"step1", "step2", "step3", "step4", "step5"};
        for (int i = 0; i < watches.length; i++)
            rule(r.root, "chain " + i, "on_write", watches[i],
                    action(r.root, "chain action " + i, methods[i]));
        int id = r.root.create(DOC, Map.of("name", "Chain"));
        throwsOf(IllegalStateException.class,
                () -> r.root.write(DOC, List.of(id), Map.of("flag", true)));
        eq(r.root.read(DOC, id, "f1"), false);
    }

    @Test("Given an automation action writing a group-restricted field; when a restricted user triggers it; then ACL denies and rolls back")
    public void automationRespectsAcl() throws Exception {
        Runtime r = new Runtime();
        rule(r.root, "secret", "on_create", "",
                action(r.root, "write secret", "write_secret"));
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int sysGroup = BddSupport.resGroup(r.root, "System", null);
        XmlIds.register(r.root, "base", "group_system",
                jodoo.core.res.ResDefs.RES_GROUPS, sysGroup, true);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(sysGroup));
        int plain = BddSupport.resUser(r.root, "plain", "Plain", company, List.of(group));
        jodoo.core.ir.AclService acl = new jodoo.core.ir.AclService();
        r.root.create(jodoo.core.ir.AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "doc create", "model_id", BddSupport.modelId(r.root, DOC),
                "perm_create", true, "active", true));
        Env user = new Env(r.mgr.current(), r.store, plain, acl);
        throwsOf(AccessError.class, () -> user.create(DOC, Map.of("name", "Denied")));
        eq(r.store.ids(DOC).size(), 0);
        eq(r.store.ids(SECRET).size(), 0);
    }

    @Test("Given a model with char, integer and boolean fields; when I import unterminated quotes, unknown columns, invalid typed values and formula payloads; then each malformed import is rejected with no records created, formula payloads are neutralized on export and a following well-formed import still succeeds")
    public void hostileCsvImportsFailClosed() throws Exception {
        Runtime r = new Runtime();
        throwsOf(IllegalArgumentException.class, () -> CsvService.importCsv(r.root, DOC,
                "name,amount\r\n\"unterminated,1\r\n", ',', false));
        throwsOf(IllegalArgumentException.class, () -> CsvService.importCsv(r.root, DOC,
                "name,ghost\r\nAlpha,1\r\n", ',', false));
        eq(r.store.ids(DOC), List.of());

        for (String csv : List.of("name,active\r\nAlpha,maybe\r\n",
                "name,amount\r\nAlpha,not-a-number\r\n",
                "name,amount\r\n,5\r\n", "name,.id\r\nAlpha,broken\r\n")) {
            CsvService.ImportResult failed = CsvService.importCsv(r.root, DOC, csv, ',', false);
            isFalse(failed.ok(), String.valueOf(failed.errors()));
            isFalse(failed.errors().isEmpty(), csv);
            eq(csv, r.store.ids(DOC), List.of());
        }

        String formula = "name,amount\r\n=cmd|'/C calc'!A0,1\r\n";
        CsvService.ImportResult stored = CsvService.importCsv(r.root, DOC, formula, ',', false);
        eq(stored.created(), 1);
        int id = r.store.ids(DOC).get(0);
        String exported = CsvService.exportCsv(r.root, DOC, List.of(id), List.of("name"), ',');
        isTrue(exported.contains("'=cmd|'/C calc'!A0"), exported);
        isFalse(CsvService.parse(exported, ',').get(1).get(1).startsWith("="), exported);

        CsvService.ImportResult ok = CsvService.importCsv(r.root, DOC,
                "name,amount\r\nBeta,2\r\n", ',', false);
        eq(ok.created(), 1);
        eq(ok.errors(), List.of());
        eq(r.store.ids(DOC).size(), 2);
    }

    @Test("Given tabular rows with spreadsheet formula payloads and numeric literals; when formatted as CSV; then formula cells are neutralized while numeric cells stay numeric")
    public void csvFormatNeutralizesFormulaPayloads() {
        List<List<String>> rows = List.of(
                List.of("name", "amount"),
                List.of("=cmd|'/C calc'!A0", "-12.5"),
                List.of(" \t@SUM(A1)", "+1+1"),
                List.of("-evil", "plain"));
        List<List<String>> parsed = CsvService.parse(CsvService.format(rows, ','), ',');
        eq(parsed.get(1).get(0), "'=cmd|'/C calc'!A0");
        eq(parsed.get(1).get(1), "-12.5");
        eq(parsed.get(2).get(0), "' \t@SUM(A1)");
        eq(parsed.get(2).get(1), "'+1+1");
        eq(parsed.get(3).get(0), "'-evil");
        eq(parsed.get(3).get(1), "plain");
        String raw = CsvService.format(rows, ',', false);
        isTrue(raw.contains("=cmd|'/C calc'!A0"));
        isTrue(CsvService.format(rows, ',').contains("'=cmd|'/C calc'!A0"));
    }
}
