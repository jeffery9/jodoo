package jodoo.core.bdd;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.config.WorkerConfig;
import jodoo.core.orm.Env;
import jodoo.core.orm.ParallelMethods;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/concurrency_scaling.feature. */
public class ConcurrencyScalingBddTest {
    private static final String RPC = "{\"jsonrpc\":\"2.0\","
            + "\"params\":{\"model\":\"sale.order\",\"method\":\"search_count\",\"args\":[]}}";

    private Store store;
    private JodooServer srv;
    private HttpClient http;

    @Before
    public void setup() {
        store = new MemoryStore();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @After
    public void teardown() {
        if (srv != null) srv.stop();
    }

    private JodooServer startServer(ServerConfig config) throws Exception {
        RpcServer rpc = new RpcServer(new RegistryManager(Fixtures.baseModels()), store);
        srv = new JodooServer(rpc, config);
        srv.start();
        return srv;
    }

    private HttpResponse<String> post(int port, String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test("Given a fresh in-memory store; when 8 threads each write and read 100 distinct rows; then all 800 rows are present with intact values")
    public void concurrentStoreRows() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                int tid = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 100; i++) {
                        int id = tid * 100 + i + 1;
                        store.put("bench.item", id, Map.of("name", tid + "-" + i, "seq", i));
                        eq(store.get("bench.item", id).get("name"), tid + "-" + i);
                    }
                }));
            }
            for (Future<?> f : futures) f.get(20, TimeUnit.SECONDS);
            size(store.ids("bench.item"), 800);
            for (int t = 0; t < 8; t++)
                for (int i = 0; i < 100; i++)
                    eq(store.get("bench.item", t * 100 + i + 1).get("name"), t + "-" + i);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test("Given a fresh in-memory store; when 8 threads each allocate 100 IDs; then all 800 IDs are unique")
    public void concurrentIds() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        java.util.Set<Integer> ids = ConcurrentHashMap.newKeySet();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++)
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 100; i++) ids.add(store.nextId("bench.item"));
                }));
            for (Future<?> f : futures) f.get(20, TimeUnit.SECONDS);
            size(ids, 800);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test("Given a fresh in-memory store; when I attempt to mutate a map returned by store.get; then mutation is rejected and the stored row is unchanged")
    public void defensiveCopy() {
        store.put("bench.item", 1, Map.of("name", "a"));
        Map<String, Object> snapshot = store.get("bench.item", 1);
        throwsOf(UnsupportedOperationException.class, () -> snapshot.put("name", "b"));
        eq(store.get("bench.item", 1).get("name"), "a");
    }

    @Test("Given default configs; then scaling and role flags have expected defaults")
    public void configDefaults() {
        ServerConfig sc = ServerConfig.defaults();
        WorkerConfig wc = WorkerConfig.defaults();
        isFalse(sc.directDispatch());
        isTrue(sc.httpEnabled());
        numEq(wc.instances(), 2);
        isTrue(wc.enabled());
        throwsOf(IllegalArgumentException.class, () -> WorkerConfig.builder().instances(0).build());
    }

    @Test("Given a bounded HTTP server with 32 request permits and 32 accept workers; when 16 clients each send 50 requests; then all 800 succeed")
    public void concurrentHttpRequests() throws Exception {
        JodooServer server = startServer(ServerConfig.builder().maxRequests(32).workers(32).build());
        int port = server.port();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int c = 0; c < 16; c++)
                futures.add(pool.submit(() -> {
                    int ok = 0;
                    for (int i = 0; i < 50; i++)
                        if (post(port, "/jsonrpc", RPC).statusCode() == 200) ok++;
                    return ok;
                }));
            int ok = 0;
            for (Future<Integer> f : futures) ok += f.get(30, TimeUnit.SECONDS);
            eq(ok, 800);
            numEq(server.stats().get("completed"), 800);
            numEq(server.stats().get("rejected"), 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test("Given a bounded HTTP server with directDispatch enabled; when a JSON-RPC request is posted; then status is 200 and stats report directDispatch true")
    public void directDispatchMode() throws Exception {
        JodooServer server = startServer(ServerConfig.builder().directDispatch(true).workers(4).maxRequests(4).build());
        eq(post(server.port(), "/jsonrpc", RPC).statusCode(), 200);
        eq(server.stats().get("directDispatch"), true);
        eq(server.stats().get("kind"), "http");
    }

    @Test("Given a bounded HTTP server with 12 request permits and 8 accept workers; then stats report the concurrency capacity")
    public void capacityStats() throws Exception {
        JodooServer server = startServer(ServerConfig.builder().maxRequests(12).workers(8).build());
        Map<String, Object> stats = server.stats();
        numEq(stats.get("maxRequests"), 12);
        numEq(stats.get("acceptThreads"), 8);
        numEq(stats.get("dispatchThreads"), 12);
        numEq(stats.get("maxConnections"), 256);
    }

    @Test("When I resolve properties with scaling and role flags; then directDispatch, httpEnabled, enabled and instances are set")
    public void scalingConfigKeys() {
        Properties p = new Properties();
        p.setProperty("server.directDispatch", "true");
        p.setProperty("server.httpEnabled", "true");
        p.setProperty("worker.enabled", "false");
        p.setProperty("worker.instances", "4");
        JodooConfig cfg = JodooConfig.plain(p);
        isTrue(cfg.server().directDispatch());
        isTrue(cfg.server().httpEnabled());
        isFalse(cfg.worker().enabled());
        numEq(cfg.worker().instances(), 4);
    }

    private Env parallelEnv() {
        return new Env(new RegistryManager(Fixtures.baseModels()).current(), store);
    }

    private List<Integer> orders(Env env, int count) throws Exception {
        List<Integer> ids = new ArrayList<>();
        for (int i = 1; i <= count; i++)
            ids.add(env.create("sale.order", Map.of("name", "o" + i)));
        return ids;
    }

    @Test("Given an Env with 12 sale.order records; when a business method is explicitly sharded over 4 shards; then each shard has its own Env pinned to the caller's registry generation, uid and context; and the merged results follow the original id order")
    public void parallelShardsIsolateEnvironments() throws Exception {
        Env env = parallelEnv().withContext(Map.of("active_test", false));
        List<Integer> ids = orders(env, 12);
        List<Map<String, Object>> seen = Collections.synchronizedList(new ArrayList<>());
        List<Integer> results = ParallelMethods.shards(env, ids, 4, (child, slice) -> {
            Map<String, Object> observed = new HashMap<>();
            observed.put("isolated", child != env);
            observed.put("generation", child.reg == env.reg);
            observed.put("uid", child.uid() == env.uid());
            observed.put("context", child.context().equals(env.context()));
            observed.put("thread", Thread.currentThread().getName());
            observed.put("slice", slice);
            seen.add(observed);
            for (int id : slice) child.write("sale.order", List.of(id), Map.of("name", "done"));
            return slice.get(0);
        });
        size(results, 4);
        size(seen, 4);
        eq(results, List.of(ids.get(0), ids.get(3), ids.get(6), ids.get(9)));
        for (Map<String, Object> observed : seen) {
            eq(observed.get("isolated"), true);
            eq(observed.get("generation"), true);
            eq(observed.get("uid"), true);
            eq(observed.get("context"), true);
            isTrue(String.valueOf(observed.get("thread")).startsWith("jodoo-shard-"));
            isFalse(((List<?>) observed.get("slice")).isEmpty());
        }
        for (int id : ids) eq(env.read("sale.order", id, "name"), "done");
    }

    @Test("Given an Env with 3 sale.order records; when a business method requests 16 shards; then only 3 non-empty shards run and an empty id list starts no shard; and a non-positive shard count is rejected")
    public void parallelShardsAreBounded() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 3);
        List<List<Integer>> slices = Collections.synchronizedList(new ArrayList<>());
        List<Integer> sizes = ParallelMethods.shards(env, ids, 16, (child, slice) -> {
            slices.add(slice);
            return slice.size();
        });
        size(slices, 3);
        eq(sizes, List.of(1, 1, 1));
        for (List<Integer> slice : slices) numEq(slice.size(), 1);
        eq(ParallelMethods.shards(env, List.of(), 4, (child, slice) -> {
            throw new IllegalStateException("body must not run");
        }), List.of());
        throwsOf(IllegalArgumentException.class, () -> ParallelMethods.shards(env, ids, 0,
                (child, slice) -> slice.size()));
    }

    @Test("Given an Env with 12 sale.order records; when one of 4 shards throws after writing; then no record is changed and the original exception propagates")
    public void parallelShardsRollBackOnFailure() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        AtomicInteger attempted = new AtomicInteger();
        int failing = ids.get(9);
        Throwable thrown = throwsOf(IllegalArgumentException.class, () ->
                ParallelMethods.shards(env, ids, 4, (child, slice) -> {
                    attempted.incrementAndGet();
                    for (int id : slice) child.write("sale.order", List.of(id), Map.of("name", "done"));
                    if (slice.contains(failing)) throw new IllegalArgumentException("shard boom");
                    return slice.size();
                }));
        eq(thrown.getMessage(), "shard boom");
        numEq(attempted.get(), 4);
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("sale.order", ids.get(i), "name"), "o" + (i + 1));
    }

    @Test("Given an Env with 12 draft sale.order records; when action_confirm is explicitly sharded over 4 shards; then every order is confirmed through the ordered method chain on its own Env; and shard results are merged in id order")
    public void batchOrderConfirmationShardsTransactions() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<Object> results = ParallelMethods.shards(env, ids, 4, (child, slice) -> {
            threads.add(Thread.currentThread().getName());
            return child.invoke("sale.order", slice, "action_confirm");
        });
        size(results, 4);
        size(threads, 4);
        eq(results, List.of("confirmed+", "confirmed+", "confirmed+", "confirmed+"));
        for (String thread : threads) isTrue(thread.startsWith("jodoo-shard-"));
        for (int id : ids) eq(env.read("sale.order", id, "state"), "confirmed");
    }

    @Test("Given an Env with 12 draft sale.order records and a confirmation that fails on one order; when action_confirm is explicitly sharded over 4 shards; then every order remains draft and the original exception propagates")
    public void failingOrderConfirmationRollsBackEveryShard() throws Exception {
        RegistryManager manager = new RegistryManager(Fixtures.baseModels());
        Env seed = new Env(manager.current(), store);
        List<Integer> ids = orders(seed, 12);
        int failing = ids.get(9);
        manager.addMethod("sale.order", "action_confirm", (c, a) -> {
            if (c.ids.contains(failing)) throw new IllegalArgumentException("confirm boom");
            return c.invokeSuper(a);
        });
        Env env = new Env(manager.current(), store);
        Throwable thrown = throwsOf(IllegalArgumentException.class, () ->
                ParallelMethods.shards(env, ids, 4, (child, slice) ->
                        child.invoke("sale.order", slice, "action_confirm")));
        eq(thrown.getMessage(), "confirm boom");
        for (int id : ids) eq(env.read("sale.order", id, "state"), "draft");
    }

    private static long heavyTask(int seed) {
        long acc = seed;
        for (int i = 1; i < 200000; i++) acc += (acc * 31 + i) % 1000003L;
        return acc;
    }

    private static List<Integer> taskItems() {
        List<Integer> items = new ArrayList<>();
        for (int i = 1; i <= 8; i++) items.add(i);
        return items;
    }

    @Test("Given 8 independent subtasks that each cost more than the dispatch overhead; when tasks is called with the subtask list; then the first subtask runs on the calling thread and the rest run on worker threads; and results are merged in input order")
    public void heavyTasksDispatchToWorkerThreads() throws Exception {
        String caller = Thread.currentThread().getName();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<Long> results = ParallelMethods.tasks(taskItems(), seed -> {
            threads.add(Thread.currentThread().getName());
            return heavyTask(seed);
        });
        size(results, 8);
        for (int i = 0; i < 8; i++) eq(results.get(i), heavyTask(i + 1));
        isTrue(threads.contains(caller));
        isTrue(threads.stream().anyMatch(n -> n.startsWith("jodoo-task-")));
    }

    @Test("Given 8 trivial independent subtasks; when tasks is called with the subtask list; then every subtask runs on the calling thread; and results are merged in input order")
    public void trivialTasksStayOnCallingThread() throws Exception {
        String caller = Thread.currentThread().getName();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        List<Integer> results = ParallelMethods.tasks(taskItems(), i -> {
            threads.add(Thread.currentThread().getName());
            return i * 2;
        });
        eq(results, List.of(2, 4, 6, 8, 10, 12, 14, 16));
        size(threads, 1);
        isTrue(threads.contains(caller));
        eq(ParallelMethods.tasks(List.<Integer>of(), i -> i), List.of());
        eq(ParallelMethods.tasks(List.of(7), i -> i * 2), List.of(14));
        throwsOf(IllegalArgumentException.class,
                () -> ParallelMethods.tasks(null, (Integer i) -> i));
    }

    @Test("Given a subtask that throws; when tasks is called with the subtask list; then the original exception propagates and no record is written")
    public void failingTaskPropagatesWithoutWrites() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        Throwable thrown = throwsOf(IllegalArgumentException.class, () ->
                ParallelMethods.tasks(taskItems(), i -> {
                    heavyTask(i);
                    if (i == 6) throw new IllegalArgumentException("task boom");
                    return i;
                }));
        eq(thrown.getMessage(), "task boom");
        size(store.ids("sale.order"), ids.size());
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("sale.order", ids.get(i), "name"), "o" + (i + 1));
    }

    @Test("Given a caller Env with an open transaction and 12 sale.order records; when one of 4 shards throws and the caller commits; then only the caller's own write is committed and no shard write leaks")
    public void callerTransactionSurvivesFailingShardRollback() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        int failing = ids.get(9);
        env.beginTransaction();
        int callerRow = env.create("sale.order", Map.of("name", "caller"));
        Throwable thrown = throwsOf(IllegalArgumentException.class, () ->
                ParallelMethods.shards(env, ids, 4, (child, slice) -> {
                    for (int id : slice) child.write("sale.order", List.of(id), Map.of("name", "done"));
                    if (slice.contains(failing)) throw new IllegalArgumentException("shard boom");
                    return slice.size();
                }));
        eq(thrown.getMessage(), "shard boom");
        env.commitTransaction();
        eq(env.read("sale.order", callerRow, "name"), "caller");
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("sale.order", ids.get(i), "name"), "o" + (i + 1));
        size(store.ids("sale.order"), ids.size() + 1);
    }

    @Test("Given a caller Env with an open transaction and 12 sale.order records; when all shards commit and the caller rolls back its own transaction; then shard writes survive and only the caller's write is undone")
    public void shardCommitsDoNotJoinTheCallerTransaction() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        env.beginTransaction();
        int callerRow = env.create("sale.order", Map.of("name", "caller"));
        List<Integer> sizes = ParallelMethods.shards(env, ids, 4, (child, slice) -> {
            for (int id : slice) child.write("sale.order", List.of(id), Map.of("name", "done"));
            return slice.size();
        });
        eq(sizes, List.of(3, 3, 3, 3));
        env.rollbackTransaction();
        isNull(store.get("sale.order", callerRow));
        for (int id : ids) eq(env.read("sale.order", id, "name"), "done");
        size(store.ids("sale.order"), ids.size());
    }

    @Test("Given a caller Env with an open transaction and heavy independent subtasks; when tasks forks subtasks and the caller rolls back; then the caller's write is undone and no store transaction was disturbed")
    public void tasksFanOutLeavesCallerTransactionStateUntouched() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 8);
        env.beginTransaction();
        int callerRow = env.create("sale.order", Map.of("name", "caller"));
        List<Long> results = ParallelMethods.tasks(taskItems(), seed -> heavyTask(seed));
        size(results, 8);
        for (int i = 0; i < 8; i++) eq(results.get(i), heavyTask(i + 1));
        env.rollbackTransaction();
        isNull(store.get("sale.order", callerRow));
        size(store.ids("sale.order"), ids.size());
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("sale.order", ids.get(i), "name"), "o" + (i + 1));
    }

    @Test("Given an Env with 12 sale.order records and a worker that interrupts itself; when one shard is interrupted at the commit barrier; then the interruption propagates and no shard write is committed")
    public void interruptedShardRollsBackEveryShard() throws Exception {
        Env env = parallelEnv();
        List<Integer> ids = orders(env, 12);
        AtomicInteger interrupted = new AtomicInteger();
        Throwable thrown = throwsOf(InterruptedException.class, () ->
                ParallelMethods.shards(env, ids, 4, (child, slice) -> {
                    for (int id : slice) child.write("sale.order", List.of(id), Map.of("name", "done"));
                    if (slice.contains(ids.get(3))) {
                        interrupted.incrementAndGet();
                        Thread.currentThread().interrupt();
                    }
                    return slice.size();
                }));
        notNull(thrown);
        eq(interrupted.get(), 1);
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("sale.order", ids.get(i), "name"), "o" + (i + 1));
    }
}
