package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.runtime.FakeJdbc;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/jdbc_pushdown.feature. */
public class JdbcPushdownBddTest {

    private static final String PREFIX = "SELECT id FROM jodoo_record WHERE model=? AND (1=1 /*cand*/)";

    private static RegistryManager manager() {
        return new RegistryManager(Fixtures.tinyModels());
    }

    private static FakeJdbc.Database seed(String name, Env env) throws Exception {
        for (int i = 0; i < 40; i++) {
            env.create("t.item", Map.of("name", "Item-" + (i % 8),
                    "qty", i % 10, "unit", 1.0 + (i % 5)));
        }
        return FakeJdbc.db(FakeJdbc.url(name));
    }

    private static List<FakeJdbc.SqlCall> candidates(FakeJdbc.Database db) {
        List<FakeJdbc.SqlCall> out = new ArrayList<>();
        for (FakeJdbc.SqlCall c : db.calls())
            if (c.sql().startsWith(PREFIX)) out.add(c);
        return out;
    }

    @Test("Given a JDBC store with 40 items and an equality domain on a stored field; when I search with an AND prefix domain of equality and in leaves; then the candidates come from a single parameterised JSONB WHERE query, no whole-model row scan is executed, and the results match an in-memory store")
    public void prefixDomainUsesParameterisedCandidateQuery() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-prefix");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-prefix", mem);
            seed("pushdown-prefix", jdbc);

            List<Object> domain = List.of("&",
                    List.of("name", "in", List.of("Item-2", "Item-3")),
                    List.of("qty", "!=", 0),
                    List.of("unit", "=", 2.0));
            db.calls().clear();
            eq("prefix search matches memory", jdbc.search("t.item", domain),
                    mem.search("t.item", domain));
            eq("prefix count matches memory",
                    jdbc.searchCount("t.item", Query.of().domain(domain)),
                    mem.searchCount("t.item", Query.of().domain(domain)));
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size("one candidate query per search", queries, 1);
            List<FakeJdbc.SqlCall> counts = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT COUNT(*) FROM jodoo_record")).toList();
            size("one SQL count query per exact count", counts, 1);
            for (FakeJdbc.SqlCall c : queries) {
                isTrue("JSONB predicate is parameterised",
                        c.sql().contains("data::jsonb") && !c.sql().contains("Item-2")
                                && !c.sql().contains("'Item-2'"));
                isTrue("no LIMIT on a superset candidate query", !c.sql().contains("LIMIT ?"));
            }
            isTrue("count predicate is parameterised", counts.get(0).sql().contains("data::jsonb")
                    && !counts.get(0).sql().contains("Item-2"));
            isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                    c.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
        }
    }

    @Test("Given a JDBC store with 40 items carrying numeric and text fields; when I search with a numeric comparison domain, an order and a limit; then the candidate SQL contains bound numeric predicates, ORDER BY and LIMIT, and the selected rows match an in-memory store")
    public void numericOrderLimitPushdown() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-order");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-order", mem);
            seed("pushdown-order", jdbc);

            Query q = Query.of()
                    .domain(List.of("&", List.of("qty", ">=", 3), List.of("qty", "<=", 7)))
                    .order("name asc, qty desc")
                    .offset(2).limit(6);
            db.calls().clear();
            eq("ordered page matches memory",
                    jdbc.searchRead("t.item", q, List.of("name", "qty", "unit")),
                    mem.searchRead("t.item", q, List.of("name", "qty", "unit")));
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size(queries, 1);
            String sql = queries.get(0).sql();
            isTrue("numeric comparison and ORDER BY pushed down",
                    sql.contains("CASE jsonb_typeof") && sql.contains(" ORDER BY ")
                            && sql.contains("COLLATE \"C\""));
            isTrue("LIMIT and OFFSET bound", sql.contains(" LIMIT ? OFFSET ?"));
        }
    }

    @Test("Given a JDBC store with 40 items and a disjunctive domain; when I search with an order and a limit; then the candidate SQL contains OR branches and LIMIT, no whole-model row scan is executed, and the selected rows match an in-memory store")
    public void exactDisjunctionPushesOrderAndLimit() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-or");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-or", mem);
            seed("pushdown-or", jdbc);

            Query q = Query.of()
                    .domain(List.of("|", List.of("name", "=", "Item-1"),
                            List.of("qty", "=", 5)))
                    .order("qty desc, name asc")
                    .limit(5);
            db.calls().clear();
            eq("disjunction page matches memory",
                    jdbc.searchRead("t.item", q, List.of("name", "qty")),
                    mem.searchRead("t.item", q, List.of("name", "qty")));
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size(queries, 1);
            isTrue("OR branches and LIMIT are pushed down",
                    queries.get(0).sql().contains(" OR ") && queries.get(0).sql().contains("LIMIT ?"));
            isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                    c.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
        }
    }

    @Test("Given a JDBC store with 40 items and a widening domain; when I search with an order and a limit; then the candidate SQL has no LIMIT clause and the selected rows match an in-memory store")
    public void wideningDomainNeverPushesLimit() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-widen");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-widen", mem);
            seed("pushdown-widen", jdbc);

            List<List<Object>> domains = List.of(
                    List.of("!", List.of("name", "=", "Item-1")),
                    List.of(List.of("partner_id.name", "=", "Acme")));
            for (List<Object> domain : domains) {
                Query q = Query.of().domain(domain).order("qty desc, name asc").limit(5);
                db.calls().clear();
                eq("widening page matches memory " + domain,
                        jdbc.searchRead("t.item", q, List.of("name", "qty")),
                        mem.searchRead("t.item", q, List.of("name", "qty")));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size(queries, 1);
                isTrue("widening domain never pushes LIMIT", !queries.get(0).sql().contains("LIMIT ?"));
            }
        }
    }

    @Test("Given a JDBC store with 40 items carrying text names; when I search with like, ilike, not like and escaped wildcard domains; then the candidate SQL contains bound LIKE patterns with ESCAPE and no LIMIT, no whole-model row scan is executed, and the results match an in-memory store")
    public void likePredicatesArePushedDown() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-like");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-like", mem);
            seed("pushdown-like", jdbc);
            mem.create("t.item", Map.of("name", "A!B", "qty", 1, "unit", 1.0));
            jdbc.create("t.item", Map.of("name", "A!B", "qty", 1, "unit", 1.0));

            List<List<Object>> domains = List.of(
                    List.of(List.of("name", "like", "Item-%")),
                    List.of(List.of("name", "ilike", "item-3")),
                    List.of(List.of("name", "not like", "Item-_")),
                    List.of(List.of("name", "not ilike", "item")),
                    List.of(List.of("name", "like", "A!B")),
                    List.of("&", List.of("name", "ilike", "ITEM"), List.of("qty", ">=", 4)));
            for (List<Object> domain : domains) {
                db.calls().clear();
                eq("like matches memory " + domain,
                        jdbc.search("t.item", domain), mem.search("t.item", domain));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size(queries, 1);
                String sql = queries.get(0).sql();
                isTrue("LIKE pushed with ESCAPE and bound pattern",
                        sql.contains("LIKE ? ESCAPE '!'") || sql.contains("NOT LIKE ? ESCAPE '!'"));
                isTrue("no LIMIT on LIKE superset", !sql.contains("LIMIT ?"));
                isTrue("patterns are bound parameters", queries.get(0).params().stream()
                        .anyMatch(p -> p instanceof String s
                                && (s.contains("!") || s.contains("%") || s.contains("_"))));
                isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                        c.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
            }
        }
    }

    @Test("Given a JDBC store with a record rule on qty; when a restricted user searches with a domain, an order and a limit; then the candidate SQL contains the bound rule predicate and no LIMIT clause, no whole-model row scan is executed, and the results match an in-memory store with the same rule")
    public void recordRulePredicatesNarrowCandidateSql() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.tinyModels());
        String url = FakeJdbc.url("pushdown-rule");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            MemoryStore memStore = new MemoryStore();
            JdbcStore jdbcStore = new JdbcStore(pool);
            new MetaAdmin(mgr, memStore, EnvRecordOps.factory(mgr, memStore));
            new MetaAdmin(mgr, jdbcStore, EnvRecordOps.factory(mgr, jdbcStore));
            Env mem = Env.bootstrap(mgr.current(), memStore);
            Env jdbc = Env.bootstrap(mgr.current(), jdbcStore);
            seed("pushdown-rule", mem);
            seed("pushdown-rule", jdbc);

            int modelId = BddSupport.modelId(jdbc, "t.item");
            for (Env root : List.of(mem, jdbc)) {
                root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "item read",
                        "model_id", modelId, "perm_read", true));
                root.create(AclDefs.IR_RULE, Map.of("name", "qty >= 5",
                        "model_id", modelId, "domain_force", "[['qty','>=',5]]",
                        "perm_read", true));
            }
            AclService acl = new AclService();
            Env userMem = new Env(mgr.current(), memStore, 42).withAcl(acl);
            Env userJdbc = new Env(mgr.current(), jdbcStore, 42).withAcl(acl);

            Query q = Query.of()
                    .domain(List.of(List.of("name", "=", "Item-1")))
                    .order("qty desc").limit(3);
            db.calls().clear();
            eq("rule-filtered page matches memory",
                    userJdbc.searchRead("t.item", q, List.of("name", "qty")),
                    userMem.searchRead("t.item", q, List.of("name", "qty")));
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size(queries, 1);
            isTrue("rule predicate narrows candidate SQL without LIMIT",
                    queries.get(0).sql().contains("CASE jsonb_typeof")
                            && !queries.get(0).sql().contains("LIMIT ?"));
            isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                    c.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
        }
    }

    @Test("Given a JDBC store with 40 items and 40 disjunctive equality branches; when I search with an order and a limit; then the candidate SQL has no LIMIT clause and the results match an in-memory store")
    public void branchBudgetWidensWithoutLimitPushdown() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-budget");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-budget", mem);
            seed("pushdown-budget", jdbc);

            List<Object> domain = new ArrayList<>();
            for (int i = 0; i < 39; i++) domain.add("|");
            for (int i = 0; i < 40; i++)
                domain.add(List.of("name", "=", "Item-" + (i % 8)));
            Query q = Query.of().domain(domain).order("qty desc, name asc").limit(5);
            db.calls().clear();
            eq("budget-widened page matches memory",
                    jdbc.searchRead("t.item", q, List.of("name", "qty")),
                    mem.searchRead("t.item", q, List.of("name", "qty")));
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size(queries, 1);
            isTrue("branch budget overflow never pushes LIMIT", !queries.get(0).sql().contains("LIMIT ?"));
        }
    }

    @Test("Given a JDBC store with sale orders, order lines and partners; when I search with one-hop and two-hop dot-path domains, an order and a limit; then the candidate SQL contains correlated EXISTS subqueries with bound model and field parameters, no whole-model row scan is executed, no LIMIT clause is pushed, and the results match an in-memory store")
    public void dotPathCorrelatedSubqueriesMatchMemory() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        String url = FakeJdbc.url("pushdown-dotpath");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            for (Env env : List.of(mem, jdbc)) {
                for (int i = 0; i < 12; i++) {
                    int partner = env.create("res.partner", Map.of("name", "Acme-" + (i % 4)));
                    int order = env.create("sale.order", Map.of("name", "SO-" + i,
                            "partner_id", partner));
                    env.create("sale.order.line", Map.of("order_id", order,
                            "product_name", "Line-" + i));
                }
            }
            List<Map.Entry<String, List<Object>>> cases = List.of(
                    Map.entry("sale.order",
                            List.of(List.of("partner_id.name", "=", "Acme-1"))),
                    Map.entry("sale.order.line",
                            List.of(List.of("order_id.partner_id.name", "=", "Acme-2"))),
                    Map.entry("sale.order",
                            List.of(List.of("partner_id.name", "like", "Acme-%"))));
            for (var c : cases) {
                Query q = Query.of().domain(c.getValue()).order("id desc").limit(3);
                db.calls().clear();
                eq("dot-path page matches memory " + c.getValue(),
                        jdbc.searchRead(c.getKey(), q, List.of("id")),
                        mem.searchRead(c.getKey(), q, List.of("id")));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size(queries, 1);
                String sql = queries.get(0).sql();
                isTrue("correlated EXISTS generated", sql.contains("EXISTS (SELECT 1 FROM jodoo_record r1"));
                isTrue("no LIMIT on dot-path superset", !sql.contains("LIMIT ?"));
                isTrue("model and field names are bound parameters",
                        queries.get(0).params().contains("res.partner")
                                || queries.get(0).params().contains("sale.order"));
                isTrue("no whole-model row scan", db.calls().stream().noneMatch(call ->
                        call.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
            }
            db.calls().clear();
            String hostile = "Acme' OR 1=1 --";
            eq("hostile dot-path value stays bound",
                    jdbc.search("sale.order", List.of(List.of("partner_id.name", "=", hostile))),
                    List.of());
            List<FakeJdbc.SqlCall> hostileQueries = candidates(db);
            size(hostileQueries, 1);
            isTrue("hostile value never interpolated",
                    !hostileQueries.get(0).sql().contains(hostile)
                            && hostileQueries.get(0).params().contains(hostile));
        }
    }

    @Test("Given a JDBC store with sale orders, order lines and partners; when I search with one-hop and two-hop dot-path order terms; then the candidate SQL contains correlated scalar subqueries in ORDER BY with bound model and field parameters, no LIMIT clause is pushed for dot-path ordering, no whole-model row scan is executed, and the results match an in-memory store")
    public void dotPathExpressionOrderPushdownMatchesMemory() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        String url = FakeJdbc.url("pushdown-dotpath-order");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            for (Env env : List.of(mem, jdbc)) {
                for (int i = 0; i < 10; i++) {
                    int partner = env.create("res.partner", Map.of("name", "Acme-" + (9 - i),
                            "vip", i % 2 == 0));
                    int order = env.create("sale.order", Map.of("name", "SO-" + i,
                            "partner_id", partner));
                    env.create("sale.order.line", Map.of("order_id", order,
                            "product_name", "Line-" + i, "qty", i % 4 + 1));
                }
            }
            List<Map.Entry<String, String>> cases = List.of(
                    Map.entry("sale.order", "partner_id.name"),
                    Map.entry("sale.order", "partner_id.vip desc"),
                    Map.entry("sale.order.line", "order_id.partner_id.name desc"),
                    Map.entry("sale.order.line", "order_id.partner_id.vip"));
            for (var c : cases) {
                String order = c.getValue();
                Query q = Query.of().order(order).limit(4);
                db.calls().clear();
                eq("dot-path order matches memory for " + c.getKey() + " by " + order,
                        jdbc.searchRead(c.getKey(), q, List.of("id")),
                        mem.searchRead(c.getKey(), q, List.of("id")));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size(queries, 1);
                String sql = queries.get(0).sql();
                isTrue("correlated scalar ORDER BY generated",
                        sql.contains("ORDER BY (SELECT ") && sql.contains(" FROM jodoo_record r1"));
                isTrue("no LIMIT on dot-path ordering", !sql.contains("LIMIT ?"));
                isTrue("comodels stay bound parameters",
                        queries.get(0).params().contains("res.partner")
                                && queries.get(0).params().contains("partner_id"));
                isTrue("no whole-model row scan", db.calls().stream().noneMatch(call ->
                        call.sql().startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
            }
        }
    }

    @Test("Given a JDBC store with hostile domain values; when I run a search with those values; then the executed SQL contains the hostile values only as bound parameters and the search returns no rows")
    public void hostileValuesRemainBoundParameters() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-injection");
        FakeJdbc.Database db = FakeJdbc.db(url);
        String hostile = "x' OR 1=1 --";
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-injection", jdbc);
            db.calls().clear();
            eq(jdbc.search("t.item", List.of(List.of("name", "=", hostile))), List.of());
            List<FakeJdbc.SqlCall> queries = candidates(db);
            size(queries, 1);
            isTrue("hostile text never interpolated into SQL",
                    !queries.get(0).sql().contains(hostile)
                            && queries.get(0).params().contains(hostile));
        }
    }

    @Test("Given a JDBC store with 40 items; when I count exact and widening domains; then exact domains use one parameterised SQL COUNT, widening domains fall back to candidate evaluation, and both match an in-memory store")
    public void searchCountPushesExactDomainsIntoSql() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-count");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-count", mem);
            seed("pushdown-count", jdbc);

            List<Object> exact = List.of("&",
                    List.of("name", "in", List.of("Item-1", "Item-2")),
                    List.of("qty", ">=", 3));
            db.calls().clear();
            eq(jdbc.searchCount("t.item", Query.of().domain(exact)),
                    mem.searchCount("t.item", Query.of().domain(exact)));
            List<FakeJdbc.SqlCall> counts = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT COUNT(*) FROM jodoo_record")).toList();
            size("one SQL count for an exact domain", counts, 1);
            isTrue("count SQL is parameterised",
                    counts.get(0).sql().contains("data::jsonb")
                            && !counts.get(0).sql().contains("Item-1")
                            && counts.get(0).params().contains("Item-1"));
            isTrue("no candidate id query or whole-model scan for an exact count",
                    candidates(db).isEmpty() && db.calls().stream().noneMatch(c ->
                            c.sql().startsWith("SELECT id, data FROM jodoo_record"
                                    + " WHERE model=? ORDER BY id")));

            List<Object> widening = List.of("|",
                    List.of("name", "ilike", "item-1%"),
                    List.of("qty", "=", 0));
            db.calls().clear();
            eq(jdbc.searchCount("t.item", Query.of().domain(widening)),
                    mem.searchCount("t.item", Query.of().domain(widening)));
            isTrue("widening count falls back to candidate evaluation",
                    db.calls().stream().noneMatch(c ->
                            c.sql().startsWith("SELECT COUNT(*) FROM jodoo_record"))
                            && !candidates(db).isEmpty());
        }
    }

    @Test("Given a JDBC store with a self-referential hierarchy carrying a materialized parent_path; when I search with single-root, multi-root and conjoined child_of domains; then the candidate SQL contains bound parent_path prefix LIKE predicates with ESCAPE, no whole-model row scan is executed, no LIMIT clause is pushed, the results match an in-memory store, and parent_of domains use bound reverse-prefix equality predicates")
    public void childOfParentPathPrefixPushdown() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.baseModels());
        defs.add(ModelDef.define("dyn", "t.node")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("t.node").build())
                .field(FieldDef.of("parent_path", FieldType.CHAR).build())
                .build());
        RegistryManager mgr = new RegistryManager(defs);
        String url = FakeJdbc.url("pushdown-child-of");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            for (Env e : List.of(mem, jdbc)) {
                int root = e.create("t.node", Map.of("name", "Root"));
                int a = e.create("t.node", Map.of("name", "A", "parent_id", root));
                int b = e.create("t.node", Map.of("name", "B", "parent_id", a));
                e.create("t.node", Map.of("name", "C", "parent_id", b));
                e.create("t.node", Map.of("name", "Other"));
            }

            List<List<Object>> domains = List.of(
                    List.of(List.of("parent_id", "child_of", 1)),
                    List.of(List.of("parent_id", "child_of", List.of(1, 3))),
                    List.of("&", List.of("parent_id", "child_of", 1),
                            List.of("name", "!=", "B")));
            for (List<Object> domain : domains) {
                db.calls().clear();
                eq("child_of search matches memory " + domain,
                        mem.search("t.node", domain), jdbc.search("t.node", domain));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size("one candidate query per child_of search", queries, 1);
                String sql = queries.get(0).sql();
                isTrue("bound parent_path prefix predicate",
                        sql.contains("data::jsonb ->> ?") && sql.contains("LIKE ? ESCAPE '!'"));
                isTrue("anchor stays a bound parameter",
                        queries.get(0).params().contains("parent_path") && !sql.contains("1/"));
                isTrue("no LIMIT on a hierarchy candidate query", !sql.contains("LIMIT ?"));
                isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                        c.sql().startsWith(
                                "SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
            }

            List<Object> hostile = List.of(List.of("parent_id", "child_of", 1));
            for (Env e : List.of(mem, jdbc))
                e.write("t.node", List.of(1), Map.of("parent_path", "1/!%_x/"));
            db.calls().clear();
            eq("hostile anchor matches memory",
                    mem.search("t.node", hostile), jdbc.search("t.node", hostile));
            List<FakeJdbc.SqlCall> hostileQueries = candidates(db);
            size("one candidate query for a hostile anchor", hostileQueries, 1);
            isTrue("anchor wildcards are escaped and bound",
                    hostileQueries.get(0).params().contains("1/!!!%!_x/%")
                            && !hostileQueries.get(0).sql().contains("1/!%_x/"));

            List<List<Object>> parentOfDomains = List.of(
                    List.of(List.of("parent_id", "parent_of", 4)),
                    List.of(List.of("parent_id", "parent_of", List.of(4, 5))),
                    List.of("&", List.of("parent_id", "parent_of", 4),
                            List.of("name", "!=", "Root")));
            for (List<Object> domain : parentOfDomains) {
                db.calls().clear();
                eq("parent_of search matches memory " + domain,
                        mem.search("t.node", domain), jdbc.search("t.node", domain));
                List<FakeJdbc.SqlCall> queries = candidates(db);
                size("one candidate query per parent_of search", queries, 1);
                String sql = queries.get(0).sql();
                isTrue("bound parent_path equality branches",
                        sql.contains("data::jsonb ->> ? = ?") || sql.contains("->> ? = ?"));
                isTrue("anchors stay bound parameters",
                        queries.get(0).params().contains("parent_path") && !sql.contains("1/"));
                isTrue("no LIMIT on a hierarchy candidate query", !sql.contains("LIMIT ?"));
                isTrue("no whole-model row scan", db.calls().stream().noneMatch(c ->
                        c.sql().startsWith(
                                "SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")));
            }
        }
    }

    @Test("Given a JDBC store with 40 items carrying grouped numeric fields; when I run read_group over an exact domain with groups and sum, avg, min, max and count aggregates; then one parameterised SQL GROUP BY query returns the groups without a whole-model row scan, the grouped rows match an in-memory store, and non-exact domains fall back to candidate evaluation")
    public void readGroupAggregatePushdown() throws Exception {
        RegistryManager mgr = manager();
        String url = FakeJdbc.url("pushdown-read-group");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            seed("pushdown-read-group", mem);
            seed("pushdown-read-group", jdbc);

            List<String> aggs = List.of("total:sum", "unit:avg", "qty:min", "qty:max",
                    "name:count", "qty:count");
            List<Object> exact = List.of("&", List.of("qty", ">=", 2), List.of("qty", "<=", 8));
            Query grouped = Query.of().domain(exact).order("qty desc");
            db.calls().clear();
            List<Map<String, Object>> jdbcRows =
                    jdbc.readGroup("t.item", grouped, List.of("qty"), aggs);
            List<Map<String, Object>> memRows =
                    mem.readGroup("t.item", grouped, List.of("qty"), aggs);
            eq("grouped rows match memory", jdbcRows, memRows);
            size("groups match the qty buckets", jdbcRows, 7);
            List<FakeJdbc.SqlCall> groupQueries = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT /*agg:first*/ MIN(id)")).toList();
            size("one parameterised GROUP BY query", groupQueries, 1);
            String sql = groupQueries.get(0).sql();
            isTrue("GROUP BY aggregates were pushed down",
                    sql.contains("GROUP BY 2") && sql.contains("COUNT(*)")
                            && sql.contains("SUM(CASE WHEN")
                            && sql.contains("COUNT(CASE WHEN")
                            && sql.contains("MIN(CASE WHEN")
                            && sql.contains("MAX(CASE WHEN")
                            && sql.contains("NULLIF(COUNT("));
            isTrue("field names and values stay bound parameters",
                    groupQueries.get(0).params().contains("total")
                            && groupQueries.get(0).params().contains("qty")
                            && !sql.contains("total") && !sql.contains("Item-"));
            isTrue("no candidate id query or whole-model row scan for the pushed aggregation",
                    candidates(db).isEmpty() && db.calls().stream().noneMatch(c ->
                            c.sql().startsWith("SELECT id, data FROM jodoo_record")));

            db.calls().clear();
            Query plain = Query.of().domain(exact);
            eq("ungrouped aggregate matches memory",
                    jdbc.readGroup("t.item", plain, List.of(),
                            List.of("unit:sum", "qty:avg", "name:count")),
                    mem.readGroup("t.item", plain, List.of(),
                            List.of("unit:sum", "qty:avg", "name:count")));
            List<FakeJdbc.SqlCall> ungrouped = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT /*agg:first*/ MIN(id)")).toList();
            size("one ungrouped aggregate query", ungrouped, 1);
            isTrue("no GROUP BY on an ungrouped aggregate",
                    !ungrouped.get(0).sql().contains("GROUP BY"));

            db.calls().clear();
            Query paged = Query.of().domain(exact).order("qty asc").limit(2).offset(1);
            eq("paged read_group matches memory",
                    jdbc.readGroup("t.item", paged, List.of("qty"), List.of("total:sum")),
                    mem.readGroup("t.item", paged, List.of("qty"), List.of("total:sum")));
            isTrue("paged read_group still pushes aggregation",
                    db.calls().stream().anyMatch(c ->
                            c.sql().startsWith("SELECT /*agg:first*/ MIN(id)"))
                            && candidates(db).isEmpty());

            db.calls().clear();
            Query empty = Query.of().domain(List.of(List.of("qty", "=", 999)));
            eq("empty grouping matches memory",
                    jdbc.readGroup("t.item", empty, List.of("qty"), List.of("total:sum")),
                    mem.readGroup("t.item", empty, List.of("qty"), List.of("total:sum")));
            isTrue("empty grouping uses the pushed SQL query",
                    db.calls().stream().anyMatch(c ->
                            c.sql().startsWith("SELECT /*agg:first*/ MIN(id)")));

            List<Object> inexact = List.of("|", List.of("name", "ilike", "Item-1%"),
                    List.of("qty", "=", 2));
            db.calls().clear();
            eq("non-exact read_group falls back and matches memory",
                    jdbc.readGroup("t.item", Query.of().domain(inexact), List.of("qty"),
                            List.of("total:sum", "name:count")),
                    mem.readGroup("t.item", Query.of().domain(inexact), List.of("qty"),
                            List.of("total:sum", "name:count")));
            isTrue("non-exact domain does not push aggregation",
                    db.calls().stream().noneMatch(c ->
                            c.sql().startsWith("SELECT /*agg:first*/ MIN(id)")));
        }
    }
}
