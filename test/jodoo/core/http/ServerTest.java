package jodoo.core.http;

import jodoo.core.config.ServerConfig;
import jodoo.core.runtime.Json;
import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static jodoo.core.test.Assert.*;

/** Bounded HTTP server admission, probing, timeout and graceful drain tests. */
public class ServerTest {
    private RegistryManager mgr;
    private Store store;
    private RpcServer rpc;
    private JodooServer srv;
    private HttpClient http;
    private String base;

    @Before
    public void setup() {
        mgr = new RegistryManager(Fixtures.baseModels());
        store = new MemoryStore();
        rpc = new RpcServer(mgr, store);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @After
    public void teardown() {
        if (srv != null) srv.stop();
    }

    private void start(ServerConfig cfg) throws Exception {
        srv = new JodooServer(rpc, cfg);
        base = "http://127.0.0.1:" + srv.start();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test("server config validates all limits and exposes defaults")
    public void configValidation() {
        ServerConfig defaults = ServerConfig.defaults();
        isTrue(defaults.maxConnections() > 0 && defaults.maxRequests() > 0
                && defaults.workers() > 0 && defaults.maxBodyBytes() > 0);
        eq(defaults.host(), "127.0.0.1");
        eq(defaults.toBuilder().workers(3).build().workers(), 3);
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder().maxRequests(0).build());
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder().maxConnections(-1).build());
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder().port(70000).build());
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder().requestTimeoutMillis(0).build());
    }

    @Test("RpcServer payload handlers are transport independent")
    public void payloadHandlers() {
        eq(rpc.handleHealth().status(), 200);
        eq(Json.object(rpc.handleHealth().json()).get("models"), 4);
        RpcServer.Reply found = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                        + "\"method\":\"search\",\"args\":[[[\"name\",\"=\",\"NO-SUCH\"]]]}}");
        eq(found.status(), 200);
        eq(Json.object(found.json()).get("result"), java.util.List.of());
        RpcServer.Reply models = rpc.handleAdmin("{\"action\":\"get_models\"}");
        eq(models.status(), 200);
        isTrue(models.json().contains("sale.order"));
        eq(rpc.handleJsonRpc("not-json").status(), 400);
        eq(rpc.handleAdmin("{\"action\":\"unknown\"}").status(), 400);
    }

    @Test("health, liveness and readiness report state and generation")
    public void healthProbes() throws Exception {
        start(ServerConfig.defaults());
        HttpResponse<String> health = get("/health");
        eq(health.statusCode(), 200);
        Map<String, Object> j = Json.object(health.body());
        eq(j.get("generation"), 1);
        eq(j.get("models"), 4);
        eq(j.get("state"), "RUNNING");
        eq(Json.object(get("/health/live").body()).get("status"), "alive");
        eq(Json.object(get("/health/ready").body()).get("status"), "ready");
    }

    @Test("request identifiers are attached to responses")
    public void requestIdHeader() throws Exception {
        start(ServerConfig.defaults());
        String first = get("/health").headers().firstValue("X-Request-Id").orElse("");
        String second = get("/health").headers().firstValue("X-Request-Id").orElse("");
        isTrue(first.startsWith("req-"), first);
        isTrue(second.startsWith("req-"), second);
        isFalse(first.equals(second));
    }

    @Test("oversized request bodies are rejected with 413 and wrong methods with 405")
    public void bodyLimitAndMethod() throws Exception {
        start(ServerConfig.builder().maxBodyBytes(64).build());
        eq(post("/jsonrpc", "{\"x\":\"" + "a".repeat(200) + "\"}").statusCode(), 413);
        HttpResponse<String> wrong = http.send(HttpRequest.newBuilder(new URI(base + "/jsonrpc"))
                .PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
                HttpResponse.BodyHandlers.ofString());
        eq(wrong.statusCode(), 405);
        eq(get("/unknown").statusCode(), 404);
    }

    @Test("slow dispatch times out with 504")
    public void dispatchTimeout() throws Exception {
        mgr.addMethod("sale.order", "slow", (c, a) -> {
            Thread.sleep(300);
            return "late";
        });
        start(ServerConfig.builder().requestTimeoutMillis(40).workers(1).build());
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                + "\"method\":\"slow\",\"args\":[[],[]]}}";
        eq(post("/jsonrpc", body).statusCode(), 504);
        numEq(srv.stats().get("timedOut"), 1);
    }

    @Test("graceful drain completes in-flight work and rejects new requests with 503")
    public void gracefulDrain() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        mgr.addMethod("sale.order", "hold", (c, a) -> {
            started.countDown();
            Thread.sleep(200);
            return "finished";
        });
        start(ServerConfig.builder().workers(2).drainTimeoutMillis(5000).build());
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                + "\"method\":\"hold\",\"args\":[[],[]]}}";
        CompletableFuture<HttpResponse<String>> inFlight =
                CompletableFuture.supplyAsync(() -> {
                    try { return post("/jsonrpc", body); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
        isTrue(started.await(3, TimeUnit.SECONDS), "handler did not start");
        CompletableFuture.runAsync(srv::stop);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (srv.state() != JodooServer.State.DRAINING && System.nanoTime() < deadline)
            Thread.sleep(5);
        eq(srv.state(), JodooServer.State.DRAINING);
        eq(get("/health/ready").statusCode(), 503);
        eq(post("/jsonrpc", body).statusCode(), 503);
        eq(inFlight.get(3, TimeUnit.SECONDS).statusCode(), 200);
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (srv.state() != JodooServer.State.STOPPED && System.nanoTime() < deadline)
            Thread.sleep(5);
        eq(srv.state(), JodooServer.State.STOPPED);
        numEq(srv.stats().get("completed"), 1);
    }
}
