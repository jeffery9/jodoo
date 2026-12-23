package jodoo.core.bdd;

import jodoo.core.orm.Env;
import jodoo.core.res.PartnerService;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/res_partner.feature. */
public class ResPartnerBddTest {
    @Test("Given a res-enabled server; when I create a company partner Acme and a child contact Alice; then complete_name is hierarchical")
    public void resPartnerHierarchy() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "parent_id", acme));
        eq(e.read(ResDefs.RES_PARTNER, alice, "complete_name"), "Acme / Alice");
        eq(e.read(ResDefs.RES_PARTNER, acme, "complete_name"), "Acme");
    }

    @Test("Given a res-enabled server; when I create a parent cycle between partners; then the second link is rejected")
    public void resPartnerCycle() throws Exception {
        Env e = resEnv(res());
        int p1 = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "P1"));
        int p2 = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "P2", "parent_id", p1));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_PARTNER, List.of(p1), Map.of("parent_id", p2)));
        isNull(e.read(ResDefs.RES_PARTNER, p1, "parent_id"));
    }

    @Test("Given a res-enabled server; when I create a company with nested contacts; then commercial_partner_id is the top company")
    public void resPartnerCommercial() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "parent_id", acme));
        int bob = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Bob", "parent_id", alice));
        eq(PartnerService.commercialPartner(e, bob), acme);
        eq(e.read(ResDefs.RES_PARTNER, bob, "commercial_partner_id"), acme);
        eq(e.read(ResDefs.RES_PARTNER, acme, "commercial_partner_id"), acme);
    }

    @Test("Given a res-enabled server; when I toggle company_type and is_company; then both stay in sync")
    public void resPartnerCompanyType() throws Exception {
        Env e = resEnv(res());
        int id = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "company_type", "company"));
        eq(e.read(ResDefs.RES_PARTNER, id, "is_company"), true);
        ResAdmin.validateAndWrite(e, ResDefs.RES_PARTNER, List.of(id), Map.of("is_company", false));
        eq(e.read(ResDefs.RES_PARTNER, id, "company_type"), "person");
    }

    @Test("Given a res-enabled server; when I create an address with country and state; then contact_address uses the country format")
    public void resPartnerAddress() throws Exception {
        Env e = resEnv(res());
        int us = resCreate(e, ResDefs.RES_COUNTRY, Map.of("name", "United States", "code", "US"));
        int ca = resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int id = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "street", "1 Main",
                "city", "SF", "zip", "94105", "state_id", ca, "country_id", us));
        String addr = String.valueOf(e.read(ResDefs.RES_PARTNER, id, "contact_address"));
        isTrue(addr.contains("1 Main") && addr.contains("SF CA 94105") && addr.contains("United States"), addr);
    }

    @Test("Given a res-enabled server; when I create a contact without a name; then validation fails")
    public void resPartnerContactRequiresName() throws Exception {
        Env e = resEnv(res());
        throwsOf(IllegalArgumentException.class,
                () -> resCreate(e, ResDefs.RES_PARTNER, Map.of("type", "contact")));
    }

    @Test("Given a res-enabled server; when I search partners by complete_name or email; then matching contacts are returned")
    public void resPartnerNameSearch() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "parent_id", acme, "email", "alice@acme.test"));
        eq(e.nameSearch(ResDefs.RES_PARTNER, "Acme / Alice", List.of(), 0).get(0).get("id"), alice);
        eq(e.nameSearch(ResDefs.RES_PARTNER, "alice@acme.test", List.of(), 0).get(0).get("id"), alice);
    }
}
