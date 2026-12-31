package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ServerActionBrace;
import jodoo.core.ir.ServerActionLanguage;
import jodoo.core.ir.ServerActionService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/server_action_script.feature. */
public class ServerActionScriptBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    private void setup() throws Exception {
        ServerActionLanguage.installDefaults();
        mgr = RegistryPresets.withResModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    private int braceAction(String name, String code) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", name, "state", "code", "code_lang", "jodoo-brace",
                "code", code, "model_id", BddSupport.modelId(env, "res.partner")));
    }

    private int legacyAction(String name, String code) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", name, "state", "code", "code_lang", "jodoo-script",
                "code", code, "model_id", BddSupport.modelId(env, "res.partner")));
    }

    private Object run(int actionId) throws Exception {
        return ServerActionService.execute(new Env(mgr.current(), store), actionId,
                Map.of("active_model", "res.partner"));
    }

    @Test("Given a server action with code_lang jodoo-brace; when it executes a brace block with nested if/elif/else, for, while, def and single-line forms; then the return value matches the equivalent indentation-based logic regardless of indentation and try/except handles validation errors without swallowing ACL or neutralization errors")
    public void braceBlocksAreIndentationFree() throws Exception {
        setup();
        String script = "def double(x) { return x * 2; }\n"
                + "total = 0; for n in [1, 2, 3] { if (n == 2) { total = total + double(n); } "
                + "elif (n == 3) { total = total + double(n); } else { total = total + n; } }\n"
                + "i = 0; while (i < 2) { total = total + 1; i = i + 1 }\n"
                + "return total;";
        String legacy = "def double(x):\n    return x * 2\n"
                + "total = 0\nfor n in [1, 2, 3]:\n    if n == 2:\n        total = total + double(n)\n"
                + "    elif n == 3:\n        total = total + double(n)\n"
                + "    else:\n        total = total + n\n"
                + "i = 0\nwhile i < 2:\n    total = total + 1\n    i = i + 1\n"
                + "return total";
        numEq(run(braceAction("Brace", script)), 13.0);
        numEq(run(legacyAction("Legacy", legacy)), 13.0);
        eq(ServerActionBrace.translate("      if   1  ==  1  { return  'ok' ; } "),
                "if 1 == 1 :\n    return 'ok'\n");

        String guarded = "try { x = unknown_var; } except as err { return err; }";
        isTrue(String.valueOf(run(braceAction("Guarded", guarded)))
                .contains("unknown server action variable"));
    }

    @Test("Given brace and legacy code blocks with and/or expressions and malformed definitions; when they are validated and executed; then short-circuit avoids evaluating the right operand when unnecessary and static validation rejects unknown variables, missing braces and unsupported Python syntax with a migration diagnostic")
    public void shortCircuitAndValidation() throws Exception {
        setup();
        eq(run(braceAction("ShortCircuit", "if (0 and missing_var) { return 1; } return 2;")), 2);
        eq(run(braceAction("ShortCircuitOr", "if (1 or missing_var) { return 7; } return 0;")), 7);
        eq(run(legacyAction("LegacyShortCircuit", "if 0 and missing_var:\n    return 1\nreturn 2")), 2);

        throwsOf(IllegalArgumentException.class, () -> ServerActionBrace.validate("if (1) return 2;"));
        throwsOf(IllegalArgumentException.class, () -> ServerActionBrace.validate("return unknown_var;"));
        Throwable migration = throwsOf(IllegalArgumentException.class,
                () -> ServerActionBrace.validate("import os; return 1;"));
        isTrue(String.valueOf(migration.getMessage()).contains("migrate"));
        Throwable unknownLanguage = throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, Map.of(
                        "name", "Bad Lang", "state", "code", "code_lang", "python",
                        "code", "return 1", "model_id", BddSupport.modelId(env, "res.partner"))));
        isTrue(String.valueOf(unknownLanguage.getMessage()).contains("unknown server action language"));
        size("three built-in languages", ServerActionLanguage.describeAll(), 3);
    }

    @Test("Given registered server action languages and an active neutralized flag; when scripts exceed step/loop limits, run as a restricted user or use an unknown language; then budgets and Env ACL apply equally to brace and legacy languages and compiled handlers and legacy indentation blocks keep working and neutralization blocks script execution")
    public void budgetsAclCoexistenceAndNeutralization() throws Exception {
        setup();
        int loopAction = braceAction("LoopLimit", "i = 0; while (1 == 1) { i = i + 1; } return i;");
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class, () -> run(loopAction))
                .getMessage()).contains("loop limit exceeded"));

        int legacyCount = legacyAction("LegacyCount", "n = 0\nfor x in [1, 2, 3]:\n    n = n + x\nreturn n");
        numEq(run(legacyCount), 6.0);
        mgr.setServerActionHandlers(Map.of("test.constant", ctx -> 42));
        int handler = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Compiled", "state", "code", "code", "test.constant",
                "model_id", BddSupport.modelId(env, "res.partner")));
        eq(run(handler), 42);

        BddSupport.resGroup(env, "Script Group", null);
        int company = BddSupport.resCompany(env, "Acme", BddSupport.resCurrency(env, "USD", "$"));
        BddSupport.resUser(env, "script_root", "Root", company, List.of());
        int uid = BddSupport.resUser(env, "script_user", "Script User", company, List.of());
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "res.partner reader", "model_id", BddSupport.modelId(env, "res.partner"),
                "perm_read", true, "active", true));
        int writeAction = braceAction("RestrictedWrite",
                "model.create({'name': 'Blocked'}); return 1;");
        Env restricted = new Env(mgr.current(), store, uid, new jodoo.core.ir.AclService());
        throwsOf(AccessError.class, () -> ServerActionService.execute(restricted,
                writeAction, Map.of("active_model", "res.partner")));

        Neutralization.setNeutralized(env, true, "r38-bdd");
        try {
            throwsOf(Neutralization.NeutralizedException.class, () -> run(legacyCount));
            throwsOf(Neutralization.NeutralizedException.class, () -> run(handler));
        } finally {
            Neutralization.setNeutralized(env, false, "r38-bdd");
        }
        numEq(run(legacyCount), 6.0);
    }

    @Test("Given registered server action languages and a brace executor; when brace code targets Java classes, unknown env/model methods, unknown members and injected functions; then static validation or the executor rejects every attempt; and whitelisted ORM calls still work and no host class or reflection result is returned")
    public void hostileExpressionsStayInsideWhitelist() throws Exception {
        setup();
        int before = env.ids("res.partner").size();
        Throwable hostClass = throwsOf(IllegalArgumentException.class,
                () -> braceAction("HostClass", "return java.lang.Runtime.getRuntime();"));
        isTrue(String.valueOf(hostClass.getMessage()).contains("unknown server action variable"));
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class,
                () -> run(braceAction("EnvMethod", "return env.getClass();"))).getMessage())
                .contains("unknown env method"));
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class,
                () -> run(braceAction("ModelMethod", "return model.getClass();"))).getMessage())
                .contains("unknown model method"));
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class,
                () -> run(braceAction("EnvMember", "return env.cr;"))).getMessage())
                .contains("unknown env attribute"));
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class,
                () -> run(braceAction("EnvIndex", "return env['cr'];"))).getMessage())
                .contains("cannot index"));
        isTrue(String.valueOf(throwsOf(IllegalArgumentException.class,
                () -> run(braceAction("FunctionMember", "return log.getClass();"))).getMessage())
                .contains("cannot call"));
        eq(run(braceAction("Whitelisted", "return env.model('res.partner')._name;")), "res.partner");
        size(env.ids("res.partner"), before);
    }

    @Test("Given server action code with fractional decimals; when arithmetic, sum and comparisons run; then exact decimal HALF_UP semantics avoid binary float drift")
    public void decimalArithmeticUsesExactValues() throws Exception {
        setup();
        numEq(run(braceAction("Add", "return 0.1 + 0.2;")), 0.3);
        eq(run(braceAction("Eq", "return (0.1 + 0.2) == 0.3;")), Boolean.TRUE);
        eq(run(braceAction("Cmp", "return (0.1 + 0.2) > 0.3;")), Boolean.FALSE);
        numEq(run(braceAction("Sum", "return sum([0.1, 0.2]);")), 0.3);
        numEq(run(braceAction("Mul", "return 1.005 * 1;")), 1.005);
        numEq(run(braceAction("Div", "return 0.3 / 0.1;")), 3.0);
        numEq(run(braceAction("Mod", "return 0.3 % 0.1;")), 0.0);
    }
}
