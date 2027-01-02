package jodoo.core.bdd;

import jodoo.core.http.RpcServer;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/res_misc.feature. */
public class ResMiscBddTest {
    @Test("Given a res-enabled server; when I inspect the registry; then every base res.* model is present")
    public void resAllModels() throws Exception {
        Fixtures.Runtime r = res();
        for (String name : ResDefs.names())
            notNull("missing " + name, r.reg().model(name));
    }

    @Test("Given a res-enabled server; when I create country, state, currency and rate; then relations are validated")
    public void resReferenceData() throws Exception {
        Env e = resEnv(res());
        int us = resCreate(e, ResDefs.RES_COUNTRY, Map.of("name", "United States", "code", "US"));
        int ca = resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int usd = resCurrency(e, "USD", "$");
        int rate = resCreate(e, ResDefs.RES_CURRENCY_RATE,
                Map.of("name", "2026-01-01", "rate", 1.0, "currency_id", usd));
        eq(e.read(ResDefs.RES_COUNTRY_STATE, ca, "country_id"), us);
        eq(e.read(ResDefs.RES_CURRENCY_RATE, rate, "currency_id"), usd);
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "Orphan", "code", "XX")));
    }

    @Test("Given a res-enabled server; when I create a bank account; then sanitized_acc_number and bank_bic are derived")
    public void resBankAccount() throws Exception {
        Env e = resEnv(res());
        int bank = resCreate(e, ResDefs.RES_BANK, Map.of("name", "Citi", "bic", "CITIUS33"));
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int acc = resCreate(e, ResDefs.RES_PARTNER_BANK, Map.of(
                "acc_number", "US12 3456 7890", "partner_id", acme, "bank_id", bank));
        eq(e.read(ResDefs.RES_PARTNER_BANK, acc, "sanitized_acc_number"), "US1234567890");
        eq(e.read(ResDefs.RES_PARTNER_BANK, acc, "bank_bic"), "CITIUS33");
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_PARTNER_BANK,
                Map.of("acc_number", "123")));
    }

    @Test("Given a res-enabled server; when I create a res.device; then it inherits res.device.log fields")
    public void resDevice() throws Exception {
        Env e = resEnv(res());
        resCreate(e, ResDefs.RES_DEVICE_LOG, Map.of("session_identifier", "s1", "platform", "web"));
        int dev = resCreate(e, ResDefs.RES_DEVICE,
                Map.of("session_identifier", "s2", "device_type", "mobile"));
        eq(e.read(ResDefs.RES_DEVICE, dev, "session_identifier"), "s2");
        eq(e.read(ResDefs.RES_DEVICE, dev, "device_type"), "mobile");
    }

    @Test("Given a res-enabled server; when I create transient settings and apikey rows; then both are readable")
    public void resTransientAndApiKeys() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int uid = resUser(e, "alice", "Alice", company, null);
        int settings = resCreate(e, ResDefs.RES_CONFIG_SETTINGS, Map.of("company_id", company));
        int key = resCreate(e, ResDefs.RES_USERS_APIKEYS,
                Map.of("name", "cli", "user_id", uid, "scope", "default"));
        eq(e.read(ResDefs.RES_CONFIG_SETTINGS, settings, "id"), settings);
        eq(e.read(ResDefs.RES_USERS_APIKEYS, key, "name"), "cli");
    }

    @Test("Given a field declared without an explicit label; when its metadata is inspected; then the label is humanized from the technical name")
    public void defaultFieldLabelIsHumanized() {
        jodoo.core.meta.FieldDef plain = jodoo.core.meta.FieldDef.of(
                "hours_per_day", jodoo.core.meta.FieldType.FLOAT).build();
        eq(plain.label, "Hours Per Day");
        jodoo.core.meta.FieldDef explicit = jodoo.core.meta.FieldDef.of(
                "hours_per_day", jodoo.core.meta.FieldType.FLOAT).label("Daily Hours").build();
        eq(explicit.label, "Daily Hours");
        jodoo.core.meta.FieldDef relation = jodoo.core.meta.FieldDef.of(
                "company_id", jodoo.core.meta.FieldType.MANY2ONE).build();
        eq(relation.label, "Company");
    }

    @Test("Given a res-enabled server; when I inspect core field metadata; then every core field has a human-readable label")
    public void resFieldLabels() {
        for (jodoo.core.meta.ModelDef def : ResDefs.defs()) {
            for (jodoo.core.meta.FieldDef f : def.fields) {
                isTrue(f.label != null && !f.label.equals(f.name) && !f.label.contains("_"),
                        "technical label for " + def.name + "." + f.name + ": " + f.label);
            }
        }
        jodoo.core.meta.ModelDef partner = ResDefs.defs().stream()
                .filter(d -> ResDefs.RES_PARTNER.equals(d.name)).findFirst().orElse(null);
        notNull("res.partner definition", partner);
        eq(partner.fields.stream().filter(f -> "name".equals(f.name)).findFirst().orElseThrow().label, "Name");
        eq(partner.fields.stream().filter(f -> "complete_name".equals(f.name)).findFirst().orElseThrow().label,
                "Complete Name");
        eq(partner.fields.stream().filter(f -> "parent_name".equals(f.name)).findFirst().orElseThrow().label,
                "Parent Name");
        eq(partner.fields.stream().filter(f -> "company_id".equals(f.name)).findFirst().orElseThrow().label,
                "Company");
        eq(partner.fields.stream().filter(f -> "ref".equals(f.name)).findFirst().orElseThrow().label,
                "Reference");
        eq(partner.fields.stream().filter(f -> "lang".equals(f.name)).findFirst().orElseThrow().label,
                "Language");
        eq(partner.fields.stream().filter(f -> "tz".equals(f.name)).findFirst().orElseThrow().label,
                "Time Zone");
        jodoo.core.meta.ModelDef settings = ResDefs.defs().stream()
                .filter(d -> ResDefs.RES_CONFIG_SETTINGS.equals(d.name)).findFirst().orElse(null);
        notNull("res.config.settings definition", settings);
        eq(settings.fields.stream().filter(f -> "currency_id".equals(f.name)).findFirst().orElseThrow().label,
                "Currency");
    }

    @Test("Given a res-enabled server; when I post get_res_models to /admin; then the inventory lists core res models")
    public void rpcResModelsInventory() throws Exception {
        Fixtures.Runtime r = res();
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true, true, true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpResponse<String> res = post(http, "http://127.0.0.1:" + port, "/admin",
                    "{\"action\":\"get_res_models\"}");
            eq(res.statusCode(), 200);
            isTrue(res.body().contains("res.partner") && res.body().contains("res.company")
                    && res.body().contains("res.users") && res.body().contains("res.groups"));
        } finally {
            srv.stop();
        }
    }
}
