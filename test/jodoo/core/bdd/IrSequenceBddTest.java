package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.ir.SequenceDefs;
import jodoo.core.ir.SequenceService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResDefs;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R27 ir.sequence formal numbering. */
public class IrSequenceBddTest {
    private static final LocalDate DATE = LocalDate.of(2026, 12, 22);

    private static Fixtures.Runtime runtime() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static int sequence(Env env, String name, String code, Map<String, Object> extra)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("code", code);
        vals.putAll(extra);
        return env.create(SequenceService.MODEL, vals);
    }

    @Test("Given a sequence with prefix, suffix, padding and increment; when numbers are allocated; then they are formatted and incremented")
    public void formattingAndIncrement() throws Exception {
        Fixtures.Runtime r = runtime();
        int id = sequence(r.env(), "Sales Order", "SO", Map.of(
                "prefix", "SO/%(year)s/%(month)s-", "suffix", "-%(doy)s",
                "padding", 5, "number_increment", 3, "number_next_actual", 1));
        eq(SequenceService.nextById(r.env(), id, DATE),
                "SO/2026/12-00001-" + String.format("%03d", DATE.getDayOfYear()));
        eq(SequenceService.nextById(r.env(), id, DATE),
                "SO/2026/12-00004-" + String.format("%03d", DATE.getDayOfYear()));
        eq(r.env().read(SequenceService.MODEL, id, "number_next_actual"), 7L);
    }

    @Test("Given an invalid sequence definition; when it is created; then validation rejects it without changing generation")
    public void invalidDefinitionRejected() throws Exception {
        Fixtures.Runtime r = runtime();
        long generation = r.mgr().generation();
        throwsOf(Exception.class, () -> sequence(r.env(), "Bad padding", "BAD", Map.of("padding", 19)));
        throwsOf(Exception.class, () -> sequence(r.env(), "Bad increment", "BAD", Map.of("number_increment", 0)));
        throwsOf(Exception.class, () -> sequence(r.env(), "Bad prefix", "BAD",
                Map.of("prefix", "%(century)s-")));
        eq(r.mgr().generation(), generation);
    }

    @Test("Given a date-ranged sequence; when the year rolls over; then a new range starts at its own number")
    public void dateRangeRollover() throws Exception {
        Fixtures.Runtime r = runtime();
        int id = sequence(r.env(), "Invoice", "INV", Map.of(
                "prefix", "%(year)s-", "padding", 4, "use_date_range", true));
        eq(SequenceService.nextById(r.env(), id, LocalDate.of(2025, 12, 31)), "2025-0001");
        eq(SequenceService.nextById(r.env(), id, LocalDate.of(2026, 1, 1)), "2026-0001");
        eq(SequenceService.nextById(r.env(), id, LocalDate.of(2026, 1, 2)), "2026-0002");
        eq(r.env().search(SequenceDefs.DATE_RANGE, List.of()).size(), 2);
    }

    @Test("Given global and company-specific sequences with the same code; when allowed_company_ids switches; then next_by_code selects the matching scope")
    public void companyScopedNextByCode() throws Exception {
        Fixtures.Runtime r = runtime();
        Env root = r.env();
        int currency = BddSupport.resCurrency(root, "USD", "$");
        int companyA = BddSupport.resCompany(root, "Alpha", currency);
        int companyB = BddSupport.resCompany(root, "Beta", currency);
        int group = BddSupport.resGroup(root, "Internal User", null);
        BddSupport.resUser(root, "admin", "Admin", companyA, List.of(group));
        int uid = BddSupport.resUser(root, "multi", "Multi", companyA, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(uid), Map.of("company_ids", List.of(companyA, companyB)));

        sequence(root, "Global Invoice", "INV", Map.of("prefix", "G-", "padding", 3));
        sequence(root, "Beta Invoice", "INV", Map.of("prefix", "B-", "padding", 3,
                "company_id", companyB));
        Env user = new Env(r.mgr().current(), r.store(), uid);
        eq(SequenceService.nextByCode(user.withContext(Map.of("allowed_company_ids", List.of(companyA))), "INV"),
                "G-001");
        eq(SequenceService.nextByCode(user.withContext(Map.of("allowed_company_ids", List.of(companyB))), "INV"),
                "B-001");
    }

    @Test("Given two stores sharing one database; when sequences are allocated concurrently or an Env rolls back; then numbers stay unique and never reused")
    public void crossProcessUniquenessAndRollbackGap() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-ir-sequence");
        jodoo.core.runtime.FakeJdbc.db(url);
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        try (ConnectionPool poolA = new ConnectionPool(url, "", "",
                     PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build());
             ConnectionPool poolB = new ConnectionPool(url, "", "",
                     PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store a = new JdbcStore(poolA);
            Store b = new JdbcStore(poolB);
            new MetaAdmin(mgr, a, EnvRecordOps.factory(mgr, a));
            int id = sequence(new Env(mgr.current(), a), "Order", "ORD",
                    Map.of("prefix", "O-", "padding", 4));
            Callable<List<String>> allocate = () -> {
                Env env = new Env(mgr.current(), a);
                List<String> out = new ArrayList<>();
                for (int i = 0; i < 20; i++)
                    out.add(SequenceService.nextById(env, id, DATE));
                return out;
            };
            ExecutorService exec = Executors.newFixedThreadPool(2);
            try {
                Future<List<String>> fa = exec.submit(allocate);
                Future<List<String>> fb = exec.submit(() -> {
                    Env env = new Env(mgr.current(), b);
                    List<String> out = new ArrayList<>();
                    for (int i = 0; i < 20; i++)
                        out.add(SequenceService.nextById(env, id, DATE));
                    return out;
                });
                List<String> all = new ArrayList<>(fa.get());
                all.addAll(fb.get());
                eq(all.size(), 40);
                eq(new java.util.LinkedHashSet<>(all).size(), 40);
            } finally {
                exec.shutdownNow();
            }
            throwsOf(IllegalStateException.class, () ->
                    new Env(mgr.current(), a).inTransaction(() -> {
                        SequenceService.nextById(new Env(mgr.current(), a), id, DATE);
                        throw new IllegalStateException("abort");
                    }));
            eq(SequenceService.nextById(new Env(mgr.current(), a), id, DATE), "O-0042");
        }
    }

    @Test("Given JSON-RPC; when next_by_code is called on ir.sequence; then the formatted number is returned")
    public void rpcNextByCode() throws Exception {
        Fixtures.Runtime r = runtime();
        sequence(r.env(), "Quotation", "Q", Map.of("prefix", "Q-", "padding", 3));
        RpcServer srv = new RpcServer(r.mgr(), r.store(), new ModuleManager(r.mgr(), r.store()),
                true, true, true);
        String body = jodoo.core.store.Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", Map.of("model", SequenceService.MODEL, "method", "next_by_code",
                        "args", List.of("Q"))));
        RpcServer.Reply reply = srv.handleJsonRpc(body);
        eq(reply.status(), 200);
        eq(jodoo.core.store.Json.object(reply.json()).get("result"), "Q-001");
    }
}
