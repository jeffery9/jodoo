package jodoo.core.http;

import jodoo.core.config.ServerConfig;
import jodoo.core.runtime.Json;
import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.Store;
import jodoo.core.config.JodooConfig;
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
import java.util.Set;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static jodoo.core.test.Assert.*;

/** Lock-free store concurrency and high-throughput HTTP serving tests. */
public class ConcurrencyTest {
    private static final String RPC = "{\"jsonrpc\":\"2.0\","
            + "\"params\":{\"model\":\"sale.order\",\"method\":\"search_count\",\"args\":[]}}";

    @Test("MemoryStore supports concurrent reads and writes without global locking")
    public void concurrentStoreReadsAndWrites() throws Exception {
        Store store = new MemoryStore();
        int threads = 8, perThread = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int tid = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) {
                        String id = tid + "-" + i;
                        store.put("bench.item", tid * perThread + i + 1,
                                Map.of("name", id, "seq", i));
                        Map<String, Object> row = store.get("bench.item", tid * perThread + i + 1);
                        eq(row.get("name"), id);
                        numEq(row.get("seq"), i);
                    }
                }));
            }
            for (Future<?> f : futures) f.get(20, TimeUnit.SECONDS);
            size(store.ids("bench.item"), threads * perThread);
            for (int t = 0; t < threads; t++)
                for (int i = 0; i < perThread; i++) {
                    Map<String, Object> row = store.get("bench.item", t * perThread + i + 1);
                    eq(row.get("name"), t + "-" + i);
                }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test("nextId allocates unique identifiers under concurrent threads")
    public void concurrentNextId() throws Exception {
        Store store = new MemoryStore();
        int threads = 8, perThread = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        Set<Integer> all = ConcurrentHashMap.newKeySet();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++)
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perThread; i++) all.add(store.nextId("bench.item"));
                }));
            for (Future<?> f : futures) f.get(20, TimeUnit.SECONDS);
            size(all, threads * perThread);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test("get returns an immutable snapshot isolated from stored rows")
    public void defensiveRowCopy() {
        Store store = new MemoryStore();
        store.put("bench.item", 1, Map.of("name", "a"));
        Map<String, Object> snapshot = store.get("bench.item", 1);
        throwsOf(UnsupportedOperationException.class, () -> snapshot.put("name", "b"));
        eq(store.get("bench.item", 1).get("name"), "a");
    }

    @Test("bounded HTTP server serves concurrent JSON-RPC requests without errors")
    public void concurrentHttpRequests() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        RpcServer rpc = new RpcServer(mgr, new MemoryStore());
        JodooServer server = new JodooServer(rpc, ServerConfig.builder()
                .maxRequests(32).workers(32).build());
        int port = server.start();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        int clients = 16, perClient = 50;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++)
                futures.add(pool.submit(() -> {
                    int ok = 0;
                    for (int i = 0; i < perClient; i++) {
                        HttpResponse<String> res = client.send(
                                HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + "/jsonrpc"))
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString(RPC)).build(),
                                HttpResponse.BodyHandlers.ofString());
                        if (res.statusCode() == 200) ok++;
                    }
                    return ok;
                }));
            int ok = 0;
            for (Future<Integer> f : futures) ok += f.get(30, TimeUnit.SECONDS);
            eq(ok, clients * perClient);
            numEq(server.stats().get("completed"), clients * perClient);
            numEq(server.stats().get("rejected"), 0);
        } finally {
            pool.shutdownNow();
            server.stop();
        }
    }

    @Test("direct-dispatch mode bypasses the dispatch thread handoff")
    public void directDispatchMode() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        RpcServer rpc = new RpcServer(mgr, new MemoryStore());
        JodooServer server = new JodooServer(rpc, ServerConfig.builder()
                .directDispatch(true).workers(4).maxRequests(4).build());
        int port = server.start();
        try {
            HttpResponse<String> res = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + "/jsonrpc"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(RPC)).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(res.statusCode(), 200);
            eq(server.stats().get("directDispatch"), true);
            eq(server.stats().get("kind"), "http");
        } finally {
            server.stop();
        }
    }

    @Test("JodooConfig resolves scaling and role flags")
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
        eq(cfg.toProperties().getProperty("worker.instances"), "4");
        throwsOf(IllegalArgumentException.class, () -> WorkerConfig.builder().instances(0).build());
    }
}
