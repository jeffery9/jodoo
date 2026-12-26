package jodoo.core.res;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Assert;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit verification of Odoo base res.* declarations, delegation and semantics. */
public final class ResModelTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    @jodoo.core.test.Before
    public void setUp() throws Exception {
        mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    @Test("all base res.* models are declared and projected into ir.model")
    public void allResModelsDeclared() {
        for (String name : ResDefs.names()) {
            notNull("missing model " + name, mgr.current().model(name));
            isTrue("missing ir.model row " + name, !env.search(MetaModelDefs.IR_MODEL,
                    List.of(List.of("model", "=", name))).isEmpty());
        }
        eq(ResDefs.names().size(), 30);
        isTrue(ResDefs.isResModel("res.partner"));
        isFalse(ResDefs.isResModel("sale.order"));
    }

    @Test("field types cover Odoo base scalar kinds")
    public void fieldTypes() throws Exception {
        FieldDef html = FieldDef.of("comment", FieldType.HTML).build();
        FieldDef bin = FieldDef.of("logo", FieldType.BINARY).build();
        FieldDef img = FieldDef.of("image", FieldType.IMAGE).build();
        FieldDef dt = FieldDef.of("create_date", FieldType.DATETIME).build();
        FieldDef json = FieldDef.of("view_group_hierarchy", FieldType.JSON).build();
        eq(FieldType.parse("html"), FieldType.HTML);
        eq(FieldType.parse("binary"), FieldType.BINARY);
        eq(FieldType.parse("image"), FieldType.IMAGE);
        eq(FieldType.parse("datetime"), FieldType.DATETIME);
        eq(FieldType.parse("json"), FieldType.JSON);
        eq(jodoo.core.expr.Values.coerce(html, "<p>hi</p>"), "<p>hi</p>");
        eq(jodoo.core.expr.Values.coerce(bin, "YWJj"), "YWJj");
        eq(jodoo.core.expr.Values.coerce(img, "YWJj"), "YWJj");
        eq(jodoo.core.expr.Values.coerce(dt, "2026-01-01 12:00:00"), "2026-01-01 12:00:00");
        eq(jodoo.core.expr.Values.coerce(json, Map.of("a", 1)), Map.of("a", 1));
        isTrue(jodoo.core.expr.Values.compatible(FieldType.JSON, List.of(1, 2)));
        isFalse(jodoo.core.expr.Values.compatible(FieldType.DATETIME, 123));
    }

    // ---------- res.partner ----------

    @Test("partner hierarchy computes complete_name and rejects parent cycles")
    public void partnerHierarchy() throws Exception {
        int acme = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Acme", "is_company", true));
        int alice = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "parent_id", acme));
        eq(env.read(ResDefs.RES_PARTNER, alice, "complete_name"), "Acme / Alice");
        eq(env.read(ResDefs.RES_PARTNER, acme, "complete_name"), "Acme");
        eq(env.read(ResDefs.RES_PARTNER, alice, "parent_name"), "Acme");
        Assert.throwsOf(IllegalArgumentException.class,
                () -> ResAdmin.validateAndWrite(env, ResDefs.RES_PARTNER, List.of(acme),
                        Map.of("parent_id", alice)));
        eq(env.read(ResDefs.RES_PARTNER, acme, "parent_id"), null);
    }

    @Test("commercial_partner_id resolves to top-level company")
    public void commercialPartner() throws Exception {
        int acme = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Acme", "company_type", "company"));
        int alice = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "parent_id", acme));
        int bob = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Bob", "parent_id", alice));
        eq(PartnerService.commercialPartner(env, bob), acme);
        eq(PartnerService.commercialPartner(env, alice), acme);
        eq(PartnerService.commercialPartner(env, acme), acme);
        eq(env.read(ResDefs.RES_PARTNER, bob, "commercial_partner_id"), acme);
    }

    @Test("company_type and is_company stay consistent")
    public void companyTypeSync() throws Exception {
        int id = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Acme", "company_type", "company"));
        eq(env.read(ResDefs.RES_PARTNER, id, "is_company"), true);
        ResAdmin.validateAndWrite(env, ResDefs.RES_PARTNER, List.of(id), Map.of("is_company", false));
        eq(env.read(ResDefs.RES_PARTNER, id, "company_type"), "person");
        ResAdmin.validateAndWrite(env, ResDefs.RES_PARTNER, List.of(id), Map.of("company_type", "company"));
        eq(env.read(ResDefs.RES_PARTNER, id, "is_company"), true);
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_PARTNER, Map.of("name", "Bad", "company_type", "bogus")));
    }

    @Test("contact_address uses country address_format and empty lines are dropped")
    public void contactAddress() throws Exception {
        int us = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY,
                Map.of("name", "United States", "code", "US"));
        int ca = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int id = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER, Map.of(
                "name", "Alice", "street", "1 Main", "city", "SF", "zip", "94105",
                "state_id", ca, "country_id", us));
        String addr = String.valueOf(env.read(ResDefs.RES_PARTNER, id, "contact_address"));
        isTrue(addr.contains("1 Main"), addr);
        isTrue(addr.contains("SF CA 94105"), addr);
        isTrue(addr.contains("United States"), addr);
        isFalse(addr.contains("\n\n"), addr);
        eq(env.read(ResDefs.RES_PARTNER, id, "country_code"), "US");
        eq(env.read(ResDefs.RES_PARTNER, id, "email_formatted"), "Alice");
    }

    @Test("contact type requires a name")
    public void contactRequiresName() throws Exception {
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_PARTNER, Map.of("type", "contact")));
        int other = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER, Map.of("type", "other"));
        eq(env.read(ResDefs.RES_PARTNER, other, "type"), "other");
    }

    @Test("partner name_search matches complete_name and email")
    public void partnerNameSearch() throws Exception {
        int acme = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Acme", "is_company", true));
        int alice = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "parent_id", acme, "email", "alice@acme.test"));
        eq(env.nameSearch(ResDefs.RES_PARTNER, "Acme / Alice", List.of(), 0).get(0).get("id"), alice);
        eq(env.nameSearch(ResDefs.RES_PARTNER, "alice@acme.test", List.of(), 0).get(0).get("id"), alice);
    }

    @Test("partner display_name falls back to model,id when name is empty")
    public void partnerNameGetFallback() throws Exception {
        int id = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER, Map.of("type", "other"));
        eq(env.nameGet(ResDefs.RES_PARTNER, List.of(id)).get(0).get("name"), "res.partner," + id);
    }

    // ---------- res.company ----------

    @Test("company mirrors its partner address bidirectionally")
    public void companyPartnerMirror() throws Exception {
        int eur = currency("EUR", "€");
        int id = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY, Map.of(
                "name", "Acme HQ", "street", "2 Market", "city", "Paris", "currency_id", eur));
        int pid = ((Number) env.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        eq(env.read(ResDefs.RES_PARTNER, pid, "name"), "Acme HQ");
        eq(env.read(ResDefs.RES_COMPANY, id, "street"), "2 Market");
        eq(env.read(ResDefs.RES_COMPANY, id, "city"), "Paris");
        ResAdmin.validateAndWrite(env, ResDefs.RES_COMPANY, List.of(id), Map.of("city", "Lyon"));
        eq(env.read(ResDefs.RES_PARTNER, pid, "city"), "Lyon");
        ResAdmin.validateAndWrite(env, ResDefs.RES_PARTNER, List.of(pid), Map.of("street", "3 River"));
        eq(env.read(ResDefs.RES_COMPANY, id, "street"), "3 River");
    }

    @Test("company parent_path and root_id reflect hierarchy")
    public void companyHierarchy() throws Exception {
        int usd = currency("USD", "$");
        int parent = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Parent", "currency_id", usd));
        int branch = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Branch", "currency_id", usd, "parent_id", parent));
        String path = String.valueOf(env.read(ResDefs.RES_COMPANY, branch, "parent_path"));
        isTrue(path.startsWith(parent + "/"), path);
        eq(CompanyService.root(env, branch), parent);
        eq(env.read(ResDefs.RES_COMPANY, branch, "root_id"), parent);
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                env, ResDefs.RES_COMPANY, List.of(parent), Map.of("parent_id", branch)));
    }

    @Test("company requires currency and partner, and protects partner from deletion")
    public void companyRequiredAndRestrict() throws Exception {
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_COMPANY, Map.of("name", "No Currency")));
        int usd = currency("USD", "$");
        Assert.throwsOf(IllegalArgumentException.class, () -> env.create(
                ResDefs.RES_COMPANY, Map.of("name", "No Partner", "currency_id", usd)));
        int id = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Protected", "currency_id", usd));
        int pid = ((Number) env.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        Assert.throwsOf(IllegalArgumentException.class,
                () -> env.unlink(ResDefs.RES_PARTNER, List.of(pid)));
    }

    // ---------- res.users & res.groups ----------

    @Test("user delegates partner fields through _inherits")
    public void userDelegation() throws Exception {
        int usd = currency("USD", "$");
        int company = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Acme", "currency_id", usd));
        int uid = ResAdmin.validateAndCreate(env, ResDefs.RES_USERS, Map.of(
                "login", "alice", "name", "Alice", "email", "alice@acme.test",
                "company_id", company, "company_ids", List.of(company)));
        int pid = ((Number) env.read(ResDefs.RES_USERS, uid, "partner_id")).intValue();
        eq(env.read(ResDefs.RES_USERS, uid, "name"), "Alice");
        eq(env.read(ResDefs.RES_PARTNER, pid, "name"), "Alice");
        eq(env.read(ResDefs.RES_USERS, uid, "active_partner"), true);
        ResAdmin.validateAndWrite(env, ResDefs.RES_USERS, List.of(uid),
                Map.of("email", "new@acme.test"));
        eq(env.read(ResDefs.RES_PARTNER, pid, "email"), "new@acme.test");
        eq(env.read(ResDefs.RES_USERS, uid, "email"), "new@acme.test");
    }

    @Test("login is required and case-insensitively unique")
    public void loginUnique() throws Exception {
        int usd = currency("USD", "$");
        int company = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Acme", "currency_id", usd));
        ResAdmin.validateAndCreate(env, ResDefs.RES_USERS, Map.of(
                "login", "alice", "name", "Alice", "company_id", company));
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_USERS, Map.of("login", "ALICE", "name", "Alice 2",
                        "company_id", company)));
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_USERS, Map.of("name", "No Login", "company_id", company)));
    }

    @Test("user company must belong to allowed company_ids")
    public void userCompanies() throws Exception {
        int usd = currency("USD", "$");
        int eur = currency("EUR", "€");
        int us = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "US Co", "currency_id", usd));
        int eu = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "EU Co", "currency_id", eur));
        int uid = ResAdmin.validateAndCreate(env, ResDefs.RES_USERS, Map.of(
                "login", "alice", "name", "Alice", "company_id", us, "company_ids", List.of(us)));
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                env, ResDefs.RES_USERS, List.of(uid), Map.of("company_id", eu)));
        eq(env.read(ResDefs.RES_USERS, uid, "company_id"), us);
    }

    @Test("implied groups propagate transitively and reject cycles")
    public void impliedGroups() throws Exception {
        int employee = group("Employee", null);
        int developer = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS,
                Map.of("name", "Developer", "implied_ids", List.of(employee)));
        int admin = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS,
                Map.of("name", "Admin", "implied_ids", List.of(developer)));
        eq(GroupService.allImplied(env, admin), List.of(admin, developer, employee));
        eq(GroupService.allImpliedBy(env, employee), List.of(employee, developer, admin));
        List<?> stored = (List<?>) env.read(ResDefs.RES_GROUPS, admin, "all_implied_ids");
        size(stored, 3);
        has(stored, employee);
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                env, ResDefs.RES_GROUPS, List.of(employee),
                Map.of("implied_ids", List.of(admin))));
    }

    @Test("self-implying group is rejected")
    public void selfImpliedGroupRejected() throws Exception {
        int g = group("Solo", null);
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                env, ResDefs.RES_GROUPS, List.of(g), Map.of("implied_ids", List.of(g))));
    }

    @Test("user has_group follows implied groups and share reflects internal group")
    public void userHasGroupAndShare() throws Exception {
        int usd = currency("USD", "$");
        int company = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Acme", "currency_id", usd));
        int employee = group("Employee", null);
        int developer = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS,
                Map.of("name", "Developer", "implied_ids", List.of(employee)));
        int uid = ResAdmin.validateAndCreate(env, ResDefs.RES_USERS, Map.of(
                "login", "dev", "name", "Dev", "company_id", company,
                "group_ids", List.of(developer)));
        isTrue(UserService.hasGroup(env, uid, developer));
        isTrue(UserService.hasGroup(env, uid, employee));
        isFalse(UserService.hasGroup(env, uid, 99999));
        List<?> all = (List<?>) env.read(ResDefs.RES_USERS, uid, "all_group_ids");
        size(all, 2);
        has(all, employee);
        eq(env.read(ResDefs.RES_USERS, uid, "share"), true);
        XmlIds.register(env, "base.group_user", ResDefs.RES_GROUPS, employee, false);
        UserService.sync(env);
        isTrue(UserService.hasGroup(env, uid, "base.group_user"));
        eq(env.read(ResDefs.RES_USERS, uid, "share"), false);
    }

    @Test("group full_name includes privilege name")
    public void groupFullName() throws Exception {
        int priv = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS_PRIVILEGE,
                Map.of("name", "Technical"));
        int g = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS,
                Map.of("name", "Developer", "privilege_id", priv));
        eq(env.read(ResDefs.RES_GROUPS, g, "full_name"), "Technical / Developer");
        eq(env.nameGet(ResDefs.RES_GROUPS, List.of(g)).get(0).get("name"), "Technical / Developer");
    }

    // ---------- other res.* ----------

    @Test("country, state, currency and rate relations are validated")
    public void referenceData() throws Exception {
        int us = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY,
                Map.of("name", "United States", "code", "US", "phone_code", 1));
        int ca = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int usd = ResAdmin.validateAndCreate(env, ResDefs.RES_CURRENCY,
                Map.of("name", "USD", "symbol", "$", "full_name", "US Dollar"));
        int rate = ResAdmin.validateAndCreate(env, ResDefs.RES_CURRENCY_RATE,
                Map.of("name", "2026-01-01", "rate", 1.0, "currency_id", usd));
        eq(env.read(ResDefs.RES_COUNTRY_STATE, ca, "country_id"), us);
        eq(env.read(ResDefs.RES_CURRENCY_RATE, rate, "currency_id"), usd);
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_COUNTRY_STATE, Map.of("name", "Orphan", "code", "XX")));
        int grp = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY_GROUP,
                Map.of("name", "North America", "country_ids", List.of(us)));
        eq(env.read(ResDefs.RES_COUNTRY_GROUP, grp, "name"), "North America");
        int lang = ResAdmin.validateAndCreate(env, ResDefs.RES_LANG,
                Map.of("name", "English", "code", "en_US", "url_code", "en", "direction", "ltr"));
        eq(env.read(ResDefs.RES_LANG, lang, "code"), "en_US");
    }

    @Test("bank account sanitization and required holder")
    public void bankAccount() throws Exception {
        int us = ResAdmin.validateAndCreate(env, ResDefs.RES_COUNTRY,
                Map.of("name", "United States", "code", "US"));
        int bank = ResAdmin.validateAndCreate(env, ResDefs.RES_BANK,
                Map.of("name", "Citi", "bic", "CITIUS33", "country", us));
        int acme = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER,
                Map.of("name", "Acme", "is_company", true, "country_id", us));
        int acc = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER_BANK, Map.of(
                "acc_number", "US12 3456 7890", "partner_id", acme, "bank_id", bank));
        eq(env.read(ResDefs.RES_PARTNER_BANK, acc, "sanitized_acc_number"), "US1234567890");
        eq(env.read(ResDefs.RES_PARTNER_BANK, acc, "bank_bic"), "CITIUS33");
        eq(env.read(ResDefs.RES_PARTNER_BANK, acc, "country_code"), "US");
        Assert.throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndCreate(
                env, ResDefs.RES_PARTNER_BANK, Map.of("acc_number", "123")));
    }

    @Test("res.device prototype-inherits res.device.log fields")
    public void deviceInheritance() throws Exception {
        int log = ResAdmin.validateAndCreate(env, ResDefs.RES_DEVICE_LOG,
                Map.of("session_identifier", "s1", "platform", "web"));
        int dev = ResAdmin.validateAndCreate(env, ResDefs.RES_DEVICE,
                Map.of("session_identifier", "s2", "device_type", "mobile"));
        eq(env.read(ResDefs.RES_DEVICE_LOG, log, "session_identifier"), "s1");
        eq(env.read(ResDefs.RES_DEVICE, dev, "session_identifier"), "s2");
        eq(env.read(ResDefs.RES_DEVICE, dev, "device_type"), "mobile");
        isTrue(mgr.current().model(ResDefs.RES_DEVICE).inherit.contains(ResDefs.RES_DEVICE_LOG));
    }

    @Test("transient settings and auxiliary user models hold records")
    public void auxiliaryModels() throws Exception {
        int settings = ResAdmin.validateAndCreate(env, ResDefs.RES_CONFIG_SETTINGS, Map.of());
        int category = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER_CATEGORY,
                Map.of("name", "VIP"));
        int industry = ResAdmin.validateAndCreate(env, ResDefs.RES_PARTNER_INDUSTRY,
                Map.of("name", "Software"));
        eq(env.read(ResDefs.RES_CONFIG_SETTINGS, settings, "id"), settings);
        eq(env.read(ResDefs.RES_PARTNER_CATEGORY, category, "name"), "VIP");
        eq(env.read(ResDefs.RES_PARTNER_INDUSTRY, industry, "name"), "Software");
    }

    @Test("ResAdmin routes semantic methods and /admin get_res_models")
    public void adminEndpoints() throws Exception {
        int usd = currency("USD", "$");
        int company = ResAdmin.validateAndCreate(env, ResDefs.RES_COMPANY,
                Map.of("name", "Acme", "currency_id", usd));
        int employee = ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS, Map.of("name", "Employee"));
        int uid = ResAdmin.validateAndCreate(env, ResDefs.RES_USERS, Map.of(
                "login", "alice", "name", "Alice", "company_id", company,
                "group_ids", List.of(employee)));
        XmlIds.register(env, "base.group_user", ResDefs.RES_GROUPS, employee, false);
        ResAdmin admin = new ResAdmin(mgr, store);
        eq(admin.handleRpc(env, ResDefs.RES_USERS, "has_group",
                List.of(List.of(uid), "base.group_user")).result(), true);
        Map<String, Object> inventory = admin.handle("get_res_models", Map.of());
        notNull(inventory);
        List<?> models = (List<?>) inventory.get("res_models");
        eq(models.size(), ResDefs.names().size());
    }

    @Test("meta_reload preserves res.* declarations")
    public void metaReloadPreservesRes() throws Exception {
        long before = mgr.generation();
        Map<String, Object> out = new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).handle("meta_reload", Map.of());
        notNull(out);
        eq(mgr.generation(), before + 1);
        notNull(mgr.current().model(ResDefs.RES_PARTNER));
        notNull(mgr.current().model(ResDefs.RES_USERS));
        eq(mgr.current().model(ResDefs.RES_USERS).proxyOf("name")[0], ResDefs.RES_PARTNER);
    }

    // ---------- helpers ----------

    private int currency(String code, String symbol) throws Exception {
        return ResAdmin.validateAndCreate(env, ResDefs.RES_CURRENCY,
                Map.of("name", code, "symbol", symbol));
    }

    private int group(String name, Integer privilege) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (privilege != null) vals.put("privilege_id", privilege);
        return ResAdmin.validateAndCreate(env, ResDefs.RES_GROUPS, vals);
    }
}
