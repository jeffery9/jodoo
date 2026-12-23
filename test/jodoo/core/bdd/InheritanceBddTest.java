package jodoo.core.bdd;

import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/inheritance.feature. */
public class InheritanceBddTest {
    @Test("Given a base runtime; when I create res.users with delegated fields; then parent fields read through")
    public void inheritanceDelegatedFields() throws Exception {
        Fixtures.Runtime r = base();
        int uid = r.env().create("res.users", Map.of(
                "login", "admin", "name", "Administrator", "email", "a@example.com"));
        eq(r.env().read("res.users", uid, "name"), "Administrator");
        eq(r.env().read("res.users", uid, "login"), "admin");
    }

    @Test("Given a sale order; when I invoke action_confirm; then super extension is applied")
    public void inheritanceMethodChain() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        eq(r.env().invoke("sale.order", List.of(oid), "action_confirm"), "confirmed+");
        eq(r.env().read("sale.order", oid, "state"), "confirmed");
    }
}
