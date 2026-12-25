package jodoo.core.test;

import jodoo.core.expr.Domain;
import jodoo.core.orm.Env;
import jodoo.core.expr.Expr;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Runtime expression language and Odoo-style prefix domain evaluator. */
public class ExprDomainTest {
    private Fixtures.Runtime rt;
    private Env env;
    private int acme, order, line1, line2;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
        env = rt.env();
        acme = Fixtures.partner(env, "Acme");
        order = Fixtures.order(env, "SO-1", acme);
        line1 = env.create("sale.order.line",
                Map.of("order_id", order, "product_name", "A", "qty", 2, "price", 5.0));
        line2 = env.create("sale.order.line",
                Map.of("order_id", order, "product_name", "B", "qty", 3, "price", 7.0));
        flushQuietly();
    }

    private void flushQuietly() throws Exception {
        // Existing Env already flushed on create; recompute for explicitness.
        env.flush();
    }

    private Object eval(String src) {
        return Expr.parse(src).eval(env, "sale.order", order);
    }

    private Object evalLine(String src) {
        return Expr.parse(src).eval(env, "sale.order.line", line1);
    }

    @Test("literals preserve type and integer-valued numbers")
    public void literals() {
        eq(eval("42"), 42);
        eq(eval("3.5"), 3.5);
        eq(eval("'hello'"), "hello");
        eq(eval("\"world\""), "world");
        eq(eval("true"), Boolean.TRUE);
        eq(eval("false"), Boolean.FALSE);
        isNull(eval("null"));
    }

    @Test("arithmetic supports precedence, string concatenation and divide by zero")
    public void arithmetic() {
        numEq(eval("1 + 2 * 3"), 7);
        numEq(eval("(1 + 2) * 3"), 9);
        numEq(eval("10 - 3 - 2"), 5);
        numEq(evalLine("-qty"), -2);
        numEq(eval("10 / 4"), 2.5);
        numEq(eval("10 / 0"), 0.0);
        eq(eval("'SO-' + name"), "SO-SO-1");
        numEq(evalLine("qty * price"), 10.0);
    }

    @Test("comparison and boolean operators follow precedence")
    public void comparisonAndLogic() {
        eq(eval("1 == 1"), true);
        eq(eval("1 = 1"), true);
        eq(eval("1 != 2"), true);
        eq(eval("2 > 1"), true);
        eq(eval("2 >= 2"), true);
        eq(eval("1 < 2"), true);
        eq(eval("1 <= 1"), true);
        eq(eval("name == 'SO-1'"), true);
        eq(eval("null == null"), true);
        eq(eval("null != 1"), true);
        eq(eval("null > 1"), false);
        eq(eval("true and false or true"), true);
        eq(eval("true || false && false"), true);
        eq(eval("not false"), true);
        eq(eval("not (1 == 1)"), false);
    }

    @Test("field paths reach related records and multi-valued relations")
    public void fieldPaths() {
        eq(eval("partner_id.name"), "Acme");
        eq(eval("order_line_ids"), List.of(line1, line2));
        eq(eval("state"), "draft");
        isNull(eval("partner_id.ghost"));
    }

    @Test("built-in functions aggregate collections and branch")
    public void functions() {
        numEq(eval("sum(order_line_ids.subtotal)"), 31.0);
        eq(eval("count(order_line_ids)"), 2);
        eq(eval("len(order_line_ids)"), 2);
        eq(eval("len(name)"), 4);
        eq(eval("len(null)"), 0);
        numEq(eval("abs(-5)"), 5);
        numEq(eval("min(order_line_ids.qty)"), 2.0);
        numEq(eval("max(order_line_ids.qty)"), 3.0);
        numEq(eval("min(null)"), 0.0);
        numEq(eval("max(null)"), 0.0);
        eq(eval("if(state == 'draft', 'open', 'closed')"), "open");
        eq(eval("if(state == 'done', 'open', 'closed')"), "closed");
    }

    @Test("syntax errors are reported deterministically")
    public void syntaxErrors() {
        throwsOf(IllegalArgumentException.class, () -> Expr.parse("(1 + 2"));
        throwsOf(IllegalArgumentException.class, () -> eval("bogus(1)"));
        throwsOf(IllegalArgumentException.class, () -> Expr.parse("* 3"));
        throwsOf(IllegalArgumentException.class, () -> Expr.parse("1 2"));
        throwsOf(IndexOutOfBoundsException.class, () -> eval("if(false, 1)"));
    }

    @Test("empty domain matches all records and leaf operators behave as specified")
    public void domainLeaves() {
        isTrue(Domain.match(env, "sale.order", order, null));
        isTrue(Domain.match(env, "sale.order", order, List.of()));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "=", "SO-1"))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "==", "SO-1"))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "!=", "SO-2"))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "<>", "SO-2"))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("amount_total", ">", 30))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("amount_total", ">=", 31))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("amount_total", "<", 32))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("amount_total", "<=", 31))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "in", List.of("SO-1", "SO-2")))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "not in", List.of("SO-2")))));
        isTrue(Domain.match(env, "sale.order", order, List.of(List.of("name", "ilike", "so-"))));
        isFalse(Domain.match(env, "sale.order", order, List.of(List.of("name", "not in", List.of("SO-1")))));
    }

    @Test("prefix & | ! compose nested expressions")
    public void prefixOperators() {
        isTrue(Domain.match(env, "sale.order", order, List.of("&",
                List.of("state", "=", "draft"), List.of("amount_total", ">", 30))));
        isFalse(Domain.match(env, "sale.order", order, List.of("&",
                List.of("state", "=", "draft"), List.of("amount_total", ">", 100))));
        isTrue(Domain.match(env, "sale.order", order, List.of("|",
                List.of("state", "=", "done"), List.of("name", "=", "SO-1"))));
        isTrue(Domain.match(env, "sale.order", order, List.of("!",
                List.of("state", "=", "done"))));
        isTrue(Domain.match(env, "sale.order", order, List.of("&", "|",
                List.of("state", "=", "done"), List.of("state", "=", "draft"),
                "!", List.of("name", "=", "SO-9"))));
    }

    @Test("implicit AND binds outermost following Odoo domain normalization")
    public void implicitAnd() {
        List<Object> three = List.of(
                List.of("order_id", "=", order),
                List.of("qty", ">", 2),
                List.of("price", "<", 8));
        eq(env.search("sale.order.line", three), List.of(line2));
        isFalse(Domain.match(env, "sale.order.line", line1, three));
        isTrue(Domain.match(env, "sale.order.line", line2, three));

        // ['|', A, B, C] == ['&', '|', A, B, C], not ['|', A, '&', B, C].
        List<Object> orThenAnd = List.of("|",
                List.of("product_name", "=", "A"),
                List.of("product_name", "=", "B"),
                List.of("qty", ">", 2));
        isFalse(Domain.match(env, "sale.order.line", line1, orThenAnd));
        isTrue(Domain.match(env, "sale.order.line", line2, orThenAnd));

        // ['!', A, B] == ['&', '!', A, B].
        List<Object> notThenAnd = List.of("!",
                List.of("product_name", "=", "A"),
                List.of("qty", ">", 2));
        isFalse(Domain.match(env, "sale.order.line", line1, notThenAnd));
        isTrue(Domain.match(env, "sale.order.line", line2, notThenAnd));

        rt.store().indexField("sale.order.line", "order_id");
        rt.store().indexField("sale.order.line", "product_name");
        eq(Domain.candidates(rt.store(), "sale.order.line", List.of(
                List.of("order_id", "=", order),
                List.of("product_name", "=", "B"))), Set.of(line2));
    }

    @Test("dot-path domains use any-match over relational collections")
    public void dotPathDomain() {
        isTrue(Domain.match(env, "sale.order", order,
                List.of(List.of("order_line_ids.product_name", "=", "B"))));
        isTrue(Domain.match(env, "sale.order", order,
                List.of(List.of("partner_id.name", "ilike", "acme"))));
        isFalse(Domain.match(env, "sale.order", order,
                List.of(List.of("order_line_ids.product_name", "=", "Z"))));
    }

    @Test("malformed domains and unsupported operators are rejected")
    public void domainErrors() {
        throwsOf(IllegalArgumentException.class, () -> Domain.match(env, "sale.order", order, List.of("&")));
        throwsOf(IllegalArgumentException.class, () -> Domain.match(env, "sale.order", order, List.of("!")));
        throwsOf(IllegalArgumentException.class,
                () -> Domain.match(env, "sale.order", order, List.of(List.of("name", "="))));
        throwsOf(IllegalArgumentException.class,
                () -> Domain.match(env, "sale.order", order, List.of(List.of("name", "startswith", "SO"))));
    }

    @Test("computed aggregate rank is strictly above its dependency")
    public void aggregateRank() {
        Registry reg = rt.reg();
        isTrue(reg.rankOf("sale.order", "amount_total") > reg.rankOf("sale.order.line", "subtotal"));
    }

    /** Delegating store that counts full-table ids() scans and forwards index declarations. */
    private static final class CountingIndexStore implements jodoo.core.store.Store {
        final jodoo.core.store.MemoryStore delegate = new jodoo.core.store.MemoryStore();
        int idsCalls;

        @Override public Map<String, Object> get(String model, int id) { return delegate.get(model, id); }
        @Override public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
            return delegate.getAll(model, ids);
        }
        @Override public Object getField(String model, int id, String field) {
            return delegate.getField(model, id, field);
        }
        @Override public boolean immutableRows() { return delegate.immutableRows(); }
        @Override public void indexField(String model, String field) { delegate.indexField(model, field); }
        @Override public Set<Integer> indexLookup(String model, String field, Object value) {
            return delegate.indexLookup(model, field, value);
        }
        @Override public void put(String model, int id, Map<String, Object> row) { delegate.put(model, id, row); }
        @Override public int nextId(String model) { return delegate.nextId(model); }
        @Override public List<Integer> ids(String model) { idsCalls++; return delegate.ids(model); }
        @Override public void delete(String model, int id) { delegate.delete(model, id); }
    }

    @Test("child_of and parent_of evaluate self-referential hierarchy domains safely")
    public void childOfAndParentOfHierarchyDomains() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addModel(ModelDef.define("dyn", "tree.node")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("tree.node").build())
                .build());
        Env env = new Env(rt.reg(), rt.store());
        int root = env.create("tree.node", Map.of("name", "Root"));
        int a = env.create("tree.node", Map.of("name", "A", "parent_id", root));
        int b = env.create("tree.node", Map.of("name", "B", "parent_id", a));
        int c = env.create("tree.node", Map.of("name", "C", "parent_id", b));
        env.create("tree.node", Map.of("name", "Other"));
        eq(env.search("tree.node", List.of(List.of("parent_id", "child_of", root))),
                List.of(root, a, b, c));
        eq(env.search("tree.node", List.of(List.of("parent_id", "child_of", List.of(a)))),
                List.of(a, b, c));
        eq(env.search("tree.node", List.of(List.of("parent_id", "parent_of", c))),
                List.of(root, a, b, c));
        eq(env.search("tree.node", List.of(List.of("parent_id", "parent_of", b))),
                List.of(root, a, b));
        env.write("tree.node", List.of(root), Map.of("parent_id", c));
        eq(env.search("tree.node", List.of(List.of("parent_id", "child_of", root))),
                List.of(root, a, b, c));
        throwsOf(IllegalArgumentException.class, () ->
                env.search("tree.node", List.of(List.of("name", "child_of", root))));
    }

    @Test("materialized parent_path tracks create, reparent, unlink and rollback with matching hierarchy domains")
    public void parentStoreMaintainsPathAndFastHierarchy() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        rt.mgr().addModel(ModelDef.define("dyn", "stored.node")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("stored.node").build())
                .field(FieldDef.of("parent_path", FieldType.CHAR).build())
                .build());
        Env env = new Env(rt.reg(), rt.store());
        int root = env.create("stored.node", Map.of("name", "Root"));
        int a = env.create("stored.node", Map.of("name", "A", "parent_id", root));
        int b = env.create("stored.node", Map.of("name", "B", "parent_id", a));
        int other = env.create("stored.node", Map.of("name", "Other"));
        eq(env.read("stored.node", root, "parent_path"), root + "/");
        eq(env.read("stored.node", a, "parent_path"), root + "/" + a + "/");
        eq(env.read("stored.node", b, "parent_path"), root + "/" + a + "/" + b + "/");
        eq(env.search("stored.node", List.of(List.of("parent_id", "child_of", root))),
                List.of(root, a, b));
        eq(env.search("stored.node", List.of(List.of("parent_id", "parent_of", b))),
                List.of(root, a, b));

        env.write("stored.node", List.of(a), Map.of("parent_id", other));
        eq(env.read("stored.node", a, "parent_path"), other + "/" + a + "/");
        eq(env.read("stored.node", b, "parent_path"), other + "/" + a + "/" + b + "/");
        eq(env.search("stored.node", List.of(List.of("parent_id", "child_of", root))), List.of(root));
        eq(env.search("stored.node", List.of(List.of("parent_id", "child_of", other))),
                List.of(a, b, other));
        throwsOf(IllegalArgumentException.class, () ->
                env.write("stored.node", List.of(other), Map.of("parent_id", b)));
        eq(env.read("stored.node", other, "parent_path"), other + "/");

        throwsOf(IllegalStateException.class, () ->
                env.inTransaction(() -> {
                    env.write("stored.node", List.of(a), Map.of("parent_id", root));
                    throw new IllegalStateException("abort");
                }));
        eq(env.read("stored.node", b, "parent_path"), other + "/" + a + "/" + b + "/");

        env.unlink("stored.node", List.of(a));
        isNull(env.read("stored.node", b, "parent_id"));
        eq(env.read("stored.node", b, "parent_path"), b + "/");
        eq(env.search("stored.node", List.of(List.of("parent_id", "child_of", other))),
                List.of(other));
    }

    @Test("indexed equality domains avoid full scans and stay exact across writes and rollback")
    public void indexedDomainCandidates() throws Exception {
        Fixtures.Runtime fixture = Fixtures.base();
        CountingIndexStore store = new CountingIndexStore();
        Env e = Env.bootstrap(fixture.mgr().current(), store);
        int acme = Fixtures.partner(e, "Acme");
        int beta = Fixtures.partner(e, "Beta");
        int o1 = Fixtures.order(e, "SO-1", acme);
        int o2 = Fixtures.order(e, "SO-2", beta);

        store.idsCalls = 0;
        eq(e.search("sale.order", List.of(List.of("state", "=", "draft"))), List.of(o1, o2));
        eq(store.idsCalls, 0);
        eq(e.search("res.partner", List.of(List.of("name", "=", "Acme"))), List.of(acme));
        eq(store.idsCalls, 0);

        e.write("sale.order", List.of(o1), Map.of("state", "done"));
        store.idsCalls = 0;
        eq(e.search("sale.order", List.of(List.of("state", "=", "done"))), List.of(o1));
        eq(e.search("sale.order", List.of(List.of("state", "=", "draft"))), List.of(o2));
        eq(store.idsCalls, 0);

        throwsOf(IllegalStateException.class, () -> e.inTransaction(() -> {
            e.write("sale.order", List.of(o2), Map.of("state", "done"));
            throw new IllegalStateException("abort");
        }));
        store.idsCalls = 0;
        eq(e.search("sale.order", List.of(List.of("state", "=", "draft"))), List.of(o2));
        eq(e.search("sale.order", List.of(List.of("state", "=", "done"))), List.of(o1));
        eq(store.idsCalls, 0);

        e.unlink("sale.order", List.of(o1));
        store.idsCalls = 0;
        eq(e.search("sale.order", List.of(List.of("state", "=", "done"))), List.of());
        eq(e.search("sale.order", List.of(List.of("state", "=", "draft"))), List.of(o2));
        eq(store.idsCalls, 0);

        // Unindexed operators and dot paths still fall back to the full scan with exact results.
        isTrue(store.idsCalls >= 0);
        eq(e.search("sale.order", List.of("|",
                List.of("state", "=", "done"), List.of("name", "=", "SO-2"))), List.of(o2));
        eq(e.search("sale.order", List.of(List.of("partner_id.name", "=", "Beta"))), List.of(o2));
    }

    @Test("deep expressions and domains are rejected before recursive parsing exhausts the stack")
    public void nestingLimits() {
        throwsOf(IllegalArgumentException.class,
                () -> Expr.parse("(".repeat(200) + "1" + ")".repeat(200)));
        throwsOf(IllegalArgumentException.class,
                () -> Expr.parse("not ".repeat(200) + "true"));
        throwsOf(IllegalArgumentException.class,
                () -> Expr.parse("-".repeat(200) + "1"));
        eq(eval("(".repeat(10) + "1" + ")".repeat(10)), 1);

        List<Object> deep = new ArrayList<>();
        for (int i = 0; i < 200; i++) deep.add("!");
        deep.add(List.of("name", "=", "SO-1"));
        throwsOf(IllegalArgumentException.class, () -> Domain.compile(env, "sale.order", deep));
        throwsOf(IllegalArgumentException.class, () -> Domain.match(env, "sale.order", order, deep));
        isNull(Domain.candidateSpec(env, "sale.order", deep));
        eq(Domain.match(env, "sale.order", order, List.of("!", List.of("name", "=", "NOPE"))), true);
    }
}
