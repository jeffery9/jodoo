package jodoo.core.bdd;

import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.res.UserService;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/res_users_groups.feature. */
public class ResUsersGroupsBddTest {
    @Test("Given a res-enabled server; when I create a user with name and email; then _inherits delegates to res.partner")
    public void resUserDelegatesPartner() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int uid = resCreate(e, ResDefs.RES_USERS, Map.of("login", "alice", "name", "Alice",
                "email", "alice@acme.test", "company_id", company, "company_ids", List.of(company)));
        int pid = ((Number) e.read(ResDefs.RES_USERS, uid, "partner_id")).intValue();
        eq(e.read(ResDefs.RES_USERS, uid, "name"), "Alice");
        eq(e.read(ResDefs.RES_PARTNER, pid, "email"), "alice@acme.test");
        eq(e.read(ResDefs.RES_USERS, uid, "active_partner"), true);
        ResAdmin.validateAndWrite(e, ResDefs.RES_USERS, List.of(uid), Map.of("email", "new@acme.test"));
        eq(e.read(ResDefs.RES_PARTNER, pid, "email"), "new@acme.test");
    }

    @Test("Given a res-enabled server; when I create users with duplicate or missing login; then validation fails")
    public void resUserLogin() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        resUser(e, "alice", "Alice", company, null);
        throwsOf(IllegalArgumentException.class,
                () -> resUser(e, "ALICE", "Alice 2", company, null));
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_USERS,
                Map.of("name", "No Login", "company_id", company)));
    }

    @Test("Given a res-enabled server; when I assign a user a company outside company_ids; then validation fails")
    public void resUserCompany() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "€");
        int us = resCompany(e, "US Co", usd);
        int eu = resCompany(e, "EU Co", eur);
        int uid = resCreate(e, ResDefs.RES_USERS, Map.of("login", "alice", "name", "Alice",
                "company_id", us, "company_ids", List.of(us)));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_USERS, List.of(uid), Map.of("company_id", eu)));
        eq(e.read(ResDefs.RES_USERS, uid, "company_id"), us);
    }

    @Test("Given a res-enabled server; when I build a chain of implied groups and close it into a cycle; then propagation works and the cycle is rejected")
    public void resGroupsImplied() throws Exception {
        Env e = resEnv(res());
        int employee = resGroup(e, "Employee", null);
        int developer = resGroup(e, "Developer", List.of(employee));
        int admin = resGroup(e, "Admin", List.of(developer));
        eq(GroupService.allImplied(e, admin), List.of(admin, developer, employee));
        eq(GroupService.allImpliedBy(e, employee), List.of(employee, developer, admin));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_GROUPS, List.of(employee), Map.of("implied_ids", List.of(admin))));
    }

    @Test("Given a res-enabled server; when I assign implied groups to a user; then has_group, all_group_ids and share reflect membership")
    public void resUserHasGroupAndShare() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int employee = resGroup(e, "Employee", null);
        int developer = resGroup(e, "Developer", List.of(employee));
        int uid = resUser(e, "dev", "Dev", company, List.of(developer));
        isTrue(UserService.hasGroup(e, uid, developer));
        isTrue(UserService.hasGroup(e, uid, employee));
        isFalse(UserService.hasGroup(e, uid, 99999));
        eq(e.read(ResDefs.RES_USERS, uid, "share"), true);
        XmlIds.register(e, "base.group_user", ResDefs.RES_GROUPS, employee, false);
        UserService.sync(e);
        isTrue(UserService.hasGroup(e, uid, "base.group_user"));
        eq(e.read(ResDefs.RES_USERS, uid, "share"), false);
    }

    @Test("Given a res-enabled server; when I create a group under a privilege; then full_name includes the privilege")
    public void resGroupFullName() throws Exception {
        Env e = resEnv(res());
        int priv = resCreate(e, ResDefs.RES_GROUPS_PRIVILEGE, Map.of("name", "Technical"));
        int g = resCreate(e, ResDefs.RES_GROUPS, Map.of("name", "Developer", "privilege_id", priv));
        eq(e.read(ResDefs.RES_GROUPS, g, "full_name"), "Technical / Developer");
    }
}
