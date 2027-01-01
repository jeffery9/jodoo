package jodoo.addons.account;

import jodoo.core.expr.Values;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.GroupService;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.eq;
import static jodoo.core.test.Assert.isTrue;

/** Gherkin BDD scenarios from addons/account/tests/features/account_roles.feature. */
public class AccountRolesBddTest {
    private final Env env;

    public AccountRolesBddTest() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("account", "sale", "purchase");
        env = new Env(manager.current(), memory);
    }

    private int gid(String xmlid) {
        return env.refId(xmlid);
    }

    private void assertRole(String module, String name, int sequence, String implied) {
        int group = gid(module + ".group_" + module + "_" + name);
        Map<String, Object> row = env.read("res.groups", List.of(group),
                List.of("name", "privilege_id", "sequence", "implied_ids")).get(0);
        isTrue(row.get("name") instanceof String, "group name must be set");
        eq(((Number) row.get("sequence")).intValue(), sequence);
        Integer privilege = Values.idsOf(row.get("privilege_id")).stream().findFirst().orElse(null);
        isTrue(privilege != null && privilege > 0, "group must bind a privilege");
        List<Integer> direct = Values.idsOf(row.get("implied_ids"));
        if (implied == null) {
            eq(direct.size(), 0);
        } else {
            eq(direct, List.of(gid(implied)));
        }
    }

    @Test("Given the account, sale and purchase addons are installed; then accounting defines Financial Read-only, Accountant and Accounting Manager groups; and Accounting Manager implies Accountant which implies Financial Read-only")
    public void accountingRoleChain() throws Exception {
        int readonly = gid("account.group_account_readonly");
        int user = gid("account.group_account_user");
        int manager = gid("account.group_account_manager");
        eq(env.read("res.groups", readonly, "name"), "Financial Read-only");
        eq(env.read("res.groups", user, "name"), "Accountant");
        eq(env.read("res.groups", manager, "name"), "Accounting Manager");
        eq(Values.idsOf(env.read("res.groups", readonly, "implied_ids")), List.of());
        eq(Values.idsOf(env.read("res.groups", user, "implied_ids")), List.of(readonly));
        eq(Values.idsOf(env.read("res.groups", manager, "implied_ids")), List.of(user));
        eq(GroupService.allImplied(env, manager), List.of(manager, user, readonly));

        int usd = env.create("res.currency", Map.of("name", "USD", "symbol", "$",
                "decimal_places", 2, "rounding", 0.01));
        int partner = env.create("res.partner", Map.of("name", "Accounting Manager"));
        int company = env.create("res.company", Map.of("name", "Main Co",
                "partner_id", partner, "currency_id", usd));
        int uid = env.create("res.users", Map.of("name", "Ava", "login", "ava@example.com",
                "partner_id", partner, "company_id", company, "group_ids", List.of(manager)));
        GroupService.sync(env);
        isTrue(GroupService.hasGroup(env, uid, "account.group_account_manager"));
        isTrue(GroupService.hasGroup(env, uid, "account.group_account_user"));
        isTrue(GroupService.hasGroup(env, uid, "account.group_account_readonly"));
        isTrue(Values.idsOf(env.read("res.users", uid, "all_group_ids")).containsAll(
                List.of(manager, user, readonly)));
    }

    @Test("Given the account, sale and purchase addons are installed; then sales defines Sales Read-only, Salesperson and Sales Manager groups; and purchase defines Purchase Read-only, Purchaser and Purchase Manager groups; and no sales or purchase group implies an accounting group; and every group is bound to a privilege with an ordered sequence")
    public void salesPurchaseChainsAndIndependence() {
        assertRole("sale", "readonly", 10, null);
        assertRole("sale", "user", 20, "sale.group_sale_readonly");
        assertRole("sale", "manager", 30, "sale.group_sale_user");
        assertRole("purchase", "readonly", 10, null);
        assertRole("purchase", "user", 20, "purchase.group_purchase_readonly");
        assertRole("purchase", "manager", 30, "purchase.group_purchase_user");
        assertRole("account", "readonly", 10, null);
        assertRole("account", "user", 20, "account.group_account_readonly");
        assertRole("account", "manager", 30, "account.group_account_user");

        for (String prefix : List.of("sale", "purchase")) {
            for (String suffix : List.of("readonly", "user", "manager")) {
                int group = gid(prefix + ".group_" + prefix + "_" + suffix);
                List<Integer> implied = GroupService.allImplied(env, group);
                isTrue(!implied.contains(gid("account.group_account_readonly")),
                        prefix + "." + suffix + " must not imply an accounting group");
            }
        }
        for (String category : List.of("Accounting", "Sales", "Purchase")) {
            eq(env.searchRead("ir.module.category", List.of(List.of("name", "=", category)),
                    List.of("id")).size(), 1);
        }
        for (String xmlid : List.of(
                "account.privilege_account_readonly", "account.privilege_account_user",
                "account.privilege_account_manager", "sale.privilege_sale_readonly",
                "sale.privilege_sale_user", "sale.privilege_sale_manager",
                "purchase.privilege_purchase_readonly", "purchase.privilege_purchase_user",
                "purchase.privilege_purchase_manager")) {
            isTrue(env.ref(xmlid) != null, "missing privilege " + xmlid);
        }
    }
}
