package jodoo.core.bdd;

import jodoo.core.orm.Env;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/res_company.feature. */
public class ResCompanyBddTest {
    @Test("Given a res-enabled server; when I create a company; then its partner mirrors the address bidirectionally")
    public void resCompanyMirror() throws Exception {
        Env e = resEnv(res());
        int eur = resCurrency(e, "EUR", "€");
        int id = resCreate(e, ResDefs.RES_COMPANY,
                Map.of("name", "Acme HQ", "street", "2 Market", "city", "Paris", "currency_id", eur));
        int pid = ((Number) e.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        eq(e.read(ResDefs.RES_PARTNER, pid, "name"), "Acme HQ");
        eq(e.read(ResDefs.RES_COMPANY, id, "city"), "Paris");
        ResAdmin.validateAndWrite(e, ResDefs.RES_COMPANY, List.of(id), Map.of("city", "Lyon"));
        eq(e.read(ResDefs.RES_PARTNER, pid, "city"), "Lyon");
    }

    @Test("Given a res-enabled server; when I create a parent and branch company; then parent_path and root_id are set")
    public void resCompanyHierarchy() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int parent = resCompany(e, "Parent", usd);
        int branch = resCreate(e, ResDefs.RES_COMPANY,
                Map.of("name", "Branch", "currency_id", usd, "parent_id", parent));
        isTrue(String.valueOf(e.read(ResDefs.RES_COMPANY, branch, "parent_path"))
                .startsWith(parent + "/"));
        eq(e.read(ResDefs.RES_COMPANY, branch, "root_id"), parent);
    }

    @Test("Given a res-enabled server; when I create a company without currency or partner; then validation fails")
    public void resCompanyRequired() throws Exception {
        Env e = resEnv(res());
        throwsOf(IllegalArgumentException.class,
                () -> resCreate(e, ResDefs.RES_COMPANY, Map.of("name", "No Currency")));
        int usd = resCurrency(e, "USD", "$");
        throwsOf(IllegalArgumentException.class,
                () -> e.create(ResDefs.RES_COMPANY, Map.of("name", "No Partner", "currency_id", usd)));
    }

    @Test("Given a res-enabled server; when I delete a company's partner; then deletion is restricted")
    public void resCompanyPartnerRestrict() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int id = resCompany(e, "Protected", usd);
        int pid = ((Number) e.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        throwsOf(IllegalArgumentException.class, () -> e.unlink(ResDefs.RES_PARTNER, List.of(pid)));
    }
}
