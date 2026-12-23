package jodoo.core.bdd;

import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/orm.feature. */
public class OrmBddTest {
    @Test("Given a sale order line with qty 2 and price 10; then line subtotal and order total are 20.0")
    public void ormComputedSubtotalAndOrderTotal() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        numEq(r.env().read("sale.order.line", lid, "subtotal"), 20.0);
        numEq(r.env().read("sale.order", oid, "amount_total"), 20.0);
    }

    @Test("Given a sale order line; when I attempt to write qty 0; then constraint fails and write rolls back")
    public void ormConstraintRollback() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.env().write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        isTrue(err.getMessage().contains("qty must be positive"));
        eq(r.env().read("sale.order.line", lid, "qty"), 2);
    }

    @Test("Given partners P1 and P2; when I search by name = P2; then one record is returned")
    public void ormDomainSearchByField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("name", "=", "P2"))), List.of(p2));
    }

    @Test("Given partners P1 and P2; when I search by id = 2; then one record is returned")
    public void ormDomainSearchByIdPseudoField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("id", "=", p2))), List.of(p2));
    }
}
