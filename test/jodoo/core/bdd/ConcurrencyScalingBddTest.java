package jodoo.core.bdd;

import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.config.WorkerConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
}
