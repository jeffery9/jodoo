package jodoo.core.bdd;

import jodoo.core.http.RpcServer;
import jodoo.core.ir.AclDefs;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/currency_conversion.feature. */
public class CurrencyConversionBddTest {

    private static int rate(Env e, String date, double companyRate, int currency, Integer company)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", date);
        vals.put("company_rate", companyRate);
        vals.put("currency_id", currency);
        if (company != null) vals.put("company_id", company);
        return resCreate(e, ResDefs.RES_CURRENCY_RATE, vals);
    }

    @Test("Given a res-enabled runtime with two currencies and one company; when I convert the same currency or via the company currency; then the amount is unchanged")
    public void sameCurrencyAndCompanyFallback() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "€");
        int company = resCompany(e, "Acme", usd);
        numEq(CurrencyService.convert(e, usd, usd, 12.345, null, company, false), 12.345);
        numEq(CurrencyService.convert(e, usd, eur, 10.0, null, company, true), 10.0);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, null, company, true), 10.0);
        numEq(CurrencyService.rate(e, eur, null, company), 1.0);
    }

    @Test("Given dated rates for a foreign currency; when I convert on different dates; then the latest rate on or before that date or the currency default applies")
    public void datedRateSelection() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "E");
        int company = resCompany(e, "Acme", usd);
        e.write(ResDefs.RES_CURRENCY, List.of(eur), Map.of("rate", 1.5));
        rate(e, "2026-01-01", 1.1, eur, null);
        rate(e, "2026-03-01", 1.25, eur, null);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, "2026-02-15", company, true), 11.0);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, "2026-03-15", company, true), 12.5);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, "2025-12-31", company, true), 15.0);
        numEq(CurrencyService.convert(e, usd, eur, 11.0, "2026-02-15", company, true), 10.0);
    }

    @Test("Given global and company-specific rates for two companies; when I convert within each company; then the company-specific rate overrides the global one")
    public void companySpecificOverridesGlobal() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "E");
        int companyA = resCompany(e, "Alpha", usd);
        int companyB = resCompany(e, "Beta", usd);
        rate(e, "2026-01-01", 1.2, eur, null);
        rate(e, "2026-01-01", 1.4, eur, companyA);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, "2026-06-01", companyA, true), 14.0);
        numEq(CurrencyService.convert(e, eur, usd, 10.0, "2026-06-01", companyB, true), 12.0);
        Env envB = e.withContext(Map.of("allowed_company_ids", List.of(companyB)));
        numEq(CurrencyService.convert(envB, eur, usd, 10.0, "2026-06-01", null, true), 12.0);
    }

    @Test("Given a res-enabled runtime with a foreign currency; when I convert with rounding or supply invalid input; then rounding uses the target quantum and invalid data is rejected")
    public void roundingAndInvalidInput() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "E");
        int company = resCompany(e, "Acme", usd);
        e.write(ResDefs.RES_CURRENCY, List.of(eur), Map.of("rounding", 0.05));
        numEq(CurrencyService.convert(e, usd, eur, 10.03, "2026-01-01", company, true), 10.05);
        numEq(CurrencyService.convert(e, usd, eur, 10.03, "2026-01-01", company, false), 10.03);
        rate(e, "2026-01-01", 1.1, eur, company);
        numEq(CurrencyService.convert(e, eur, usd, 0.1, "2026-01-01", company, false), 0.11);
        rate(e, "2026-01-01", -1.0, eur, company);
        throwsOf(IllegalArgumentException.class,
                () -> CurrencyService.convert(e, eur, usd, 10.0, "2026-02-01", company, true));
        throwsOf(IllegalArgumentException.class,
                () -> CurrencyService.convert(e, eur, usd, 10.0, "2026/02/01", company, true));
        throwsOf(IllegalArgumentException.class,
                () -> CurrencyService.convert(e, 9999, usd, 10.0, null, company, true));
    }

    @Test("Given a res-enabled RPC server with dated rates and a restricted user; when I call currency_convert; then the dated rate is applied and ACL filters the rate table")
    public void rpcCurrencyConvertAndAcl() throws Exception {
        Fixtures.Runtime r = res();
        Env root = r.env();
        int usd = resCurrency(root, "USD", "$");
        int company = resCompany(root, "Acme", usd);
        int eur = resCurrency(root, "EUR", "E");
        rate(root, "2026-01-01", 1.2, eur, null);
        rate(root, "2026-01-01", 1.5, eur, company);
        int group = resGroup(root, "Rate Readers", null);
        jodoo.core.res.GroupService.sync(root);
        BddSupport.resUser(root, "admin", "Admin", company, List.of(group));
        int uid = BddSupport.resUser(root, "reader", "Reader", company, List.of(group));
        for (String model : List.of(ResDefs.RES_CURRENCY, ResDefs.RES_COMPANY,
                ResDefs.RES_CURRENCY_RATE)) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("name", "read " + model);
            vals.put("model_id", BddSupport.modelId(root, model));
            vals.put("group_id", group);
            vals.put("perm_read", true);
            root.create(AclDefs.IR_MODEL_ACCESS, vals);
        }
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true, true, true);
        Object ok = rpc(srv, "currency_convert",
                List.of(eur, usd, 10.0, "2026-06-01", company, true), Env.SUPERUSER_ID);
        numEq(((Number) ok).doubleValue(), 15.0);
        root.create(AclDefs.IR_RULE, Map.of(
                "name", "own company rates",
                "model_id", BddSupport.modelId(root, ResDefs.RES_CURRENCY_RATE),
                "domain_force", "[('company_id', '!=', user.company_id.id)]"));
        Object restricted = rpc(srv, "currency_convert",
                List.of(eur, usd, 10.0, "2026-06-01", company, true), uid);
        numEq(((Number) restricted).doubleValue(), 12.0);
    }

    private static Object rpc(RpcServer srv, String method, List<Object> args, int uid) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("method", method);
        params.put("args", args);
        params.put("context", Map.of("uid", uid));
        RpcServer.Reply reply = srv.handleJsonRpc(
                Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw", "params", params)));
        Map<String, Object> parsed = Json.object(reply.json());
        if (reply.status() != 200)
            throw new IllegalStateException(reply.status() + ": " + reply.json());
        return parsed.get("result");
    }
}
