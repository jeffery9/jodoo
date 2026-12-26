package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.orm.Env;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.Worker;
import jodoo.core.config.WorkerConfig;
import jodoo.core.worker.WorkerDefs;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/server_worker.feature. */
public class ServerWorkerBddTest {
    private RegistryManager mgr;
    private Store store;
    private AtomicLong clock;
    private Worker worker;
    private JobQueue queue;
    private RpcServer rpc;
    private JodooServer srv;
    private HttpClient http;
    private String base;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        store = new MemoryStore();
        clock = new AtomicLong(1000L);
        rpc = new RpcServer(mgr, store);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        restart(ServerConfig.defaults(), defaultWorkerConfig(false));
    }

    @After
    public void teardown() {
        if (srv != null) srv.stop();
    }

    private WorkerConfig defaultWorkerConfig(boolean cron) {
        return WorkerConfig.builder().ownerId("w1").leaseMillis(30_000L)
                .pollIntervalMillis(10_000).backoffBaseMillis(500L)
                .maxAttempts(3).cronEnabled(cron).build();
    }

    private void restart(ServerConfig scfg, WorkerConfig wcfg) throws Exception {
        if (srv != null) srv.stop();
        worker = new Worker(mgr, store, wcfg, clock::get);
        queue = worker.queue();
        srv = new JodooServer(rpc, scfg, worker);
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

    private HttpResponse<String> admin(String action, String extra) throws Exception {
        return post("/admin", "{\"action\":\"" + action + "\"" + extra + "}");
    }

    private JobQueue.Job enqueue(String kind, String name, Map<String, Object> payload,
                                 Integer maxAttempts, Integer sequence, String singletonKey) throws Exception {
        Env env = queue.env();
        int id = queue.enqueue(env, kind, name, payload, maxAttempts, sequence,
                singletonKey, null, clock.get());
        return queue.get(env, id);
    }

    private void awaitState(int id, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            JobQueue.Job j = queue.get(queue.env(), id);
            if (j != null && expected.equals(j.state())) return;
            Thread.sleep(5);
        }
        eq(queue.get(queue.env(), id).state(), expected);
    }

    @Test("Given a bounded HTTP server with an attached worker; when I request /health, /health/live and /health/ready; then the health reports the current generation and model count and liveness and readiness both return 200")
    public void healthProbes() throws Exception {
        HttpResponse<String> h = get("/health");
        Map<String, Object> body = Json.object(h.body());
        eq(h.statusCode(), 200);
        eq(body.get("generation"), 1);
        eq(body.get("models"), 6);
        eq(body.get("state"), "RUNNING");
        notNull(body.get("worker"));
        eq(get("/health/live").statusCode(), 200);
        eq(get("/health/ready").statusCode(), 200);
    }

    @Test("Given a bounded HTTP server with an attached worker; when I request /health; then the response header X-Request-Id starts with req-")
    public void requestId() throws Exception {
        String id = get("/health").headers().firstValue("X-Request-Id").orElse("");
        isTrue(id.startsWith("req-"), id);
    }

    @Test("Given a bounded HTTP server with an attached worker; when I post an oversized body to /jsonrpc; then the response status is 413")
    public void oversizedBody() throws Exception {
        restart(ServerConfig.builder().maxBodyBytes(64).build(), defaultWorkerConfig(false));
        eq(post("/jsonrpc", "{\"x\":\"" + "a".repeat(200) + "\"}").statusCode(), 413);
    }

    @Test("Given a bounded HTTP server with an attached worker; when I send /jsonrpc requests with negative, non-numeric and oversized Content-Length headers; then each response is 400 or 413 without a stack trace and /health still returns 200 with the same generation")
    public void hostileContentLengthFraming() throws Exception {
        long generation = ((Number) Json.object(get("/health").body()).get("generation")).longValue();
        List<String> requests = List.of(
                "POST /jsonrpc HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                        + "Content-Length: -1\r\n\r\n{}",
                "POST /jsonrpc HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                        + "Content-Length: abc\r\n\r\n{}",
                "POST /jsonrpc HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                        + "Content-Length: 100000\r\n\r\n{}",
                "POST /jsonrpc HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                        + "Content-Length: 9007199254740993\r\n\r\n{}",
                "POST /jsonrpc HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                        + "Content-Length: 5\r\n\r\n{}");
        List<Integer> statuses = new java.util.ArrayList<>();
        for (String request : requests) {
            String response = rawRequest(request);
            int status = Integer.parseInt(response.split(" ")[1]);
            statuses.add(status);
            isTrue(status == 400 || status == 413, response);
            isFalse(response.contains("\tat ") || response.contains("at jodoo"), response);
            if (status == 413) isTrue(response.contains("request body too large"), response);
            if (response.contains("{\"error\":")) {
                String json = response.substring(response.indexOf("{\"error\":"));
                isTrue(Json.object(json).containsKey("error"), json);
            }
        }
        isTrue(statuses.contains(400), String.valueOf(statuses));
        isTrue(statuses.contains(413), String.valueOf(statuses));
        HttpResponse<String> health = get("/health");
        eq(health.statusCode(), 200);
        eq(((Number) Json.object(health.body()).get("generation")).longValue(), generation);
    }

    @Test("Given a server with a 256-byte body limit; when I post deeply nested, truncated and non-object JSON bodies to /jsonrpc; then oversized bodies return 413 and small malformed bodies return 400 and the server still returns request identifiers on /health")
    public void hostileBodiesUnderSmallLimit() throws Exception {
        restart(ServerConfig.builder().maxBodyBytes(256).build(), defaultWorkerConfig(false));
        eq(post("/jsonrpc", "[".repeat(200) + "]".repeat(200)).statusCode(), 413);
        eq(post("/jsonrpc", "{\"x\":\"" + "a".repeat(300) + "\"}").statusCode(), 413);
        for (String body : List.of("[]", "42", "{} {}", "[".repeat(64) + "]".repeat(64),
                "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"x\\",
                "{\"params\":{\"args\":[\"\\u12\"]}}")) {
            HttpResponse<String> res = post("/jsonrpc", body);
            eq(body, res.statusCode(), 400);
            isTrue(Json.object(res.body()).containsKey("error"), res.body());
        }
        HttpResponse<String> health = get("/health");
        eq(health.statusCode(), 200);
        isTrue(health.headers().firstValue("X-Request-Id").orElse("").startsWith("req-"));
    }

    private String rawRequest(String request) throws Exception {
        try (java.net.Socket socket = new java.net.Socket("127.0.0.1", new URI(base).getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            socket.shutdownOutput();
            return new String(socket.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test("Given a server with at most 1 concurrent request and 0 ms permit wait; when I hold the only request permit and send another request; then the rejected response status is 503 and after releasing the permit a new request returns 200")
    public void permitExhaustion() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        mgr.addMethod("sale.order", "hold", (c, a) -> {
            started.countDown();
            Thread.sleep(250);
            return "done";
        });
        restart(ServerConfig.builder().maxRequests(1).workers(2).permitWaitMillis(0).build(),
                defaultWorkerConfig(false));
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                + "\"method\":\"hold\",\"args\":[[],[]]}}";
        CompletableFuture<HttpResponse<String>> first =
                CompletableFuture.supplyAsync(() -> {
                    try { return post("/jsonrpc", body); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
        isTrue(started.await(3, TimeUnit.SECONDS), "first request did not start");
        eq(post("/jsonrpc", body).statusCode(), 503);
        eq(first.get(3, TimeUnit.SECONDS).statusCode(), 200);
        eq(get("/health").statusCode(), 200);
    }

    @Test("Given a server with a 40 ms request timeout; when I invoke a method that sleeps for 300 ms; then the response status is 504")
    public void dispatchTimeout() throws Exception {
        mgr.addMethod("sale.order", "slow", (c, a) -> {
            Thread.sleep(300);
            return "late";
        });
        restart(ServerConfig.builder().requestTimeoutMillis(40).workers(1).build(),
                defaultWorkerConfig(false));
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                + "\"method\":\"slow\",\"args\":[[],[]]}}";
        eq(post("/jsonrpc", body).statusCode(), 504);
    }

    @Test("Given a bounded HTTP server with an attached worker; when I stop the server while a request is in flight; then the in-flight request returns 200 and a request after drain returns 503 and the server state is STOPPED")
    public void gracefulDrain() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        mgr.addMethod("sale.order", "hold", (c, a) -> {
            started.countDown();
            Thread.sleep(200);
            return "finished";
        });
        restart(ServerConfig.builder().workers(2).drainTimeoutMillis(5000).build(),
                defaultWorkerConfig(false));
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
        eq(get("/health/ready").statusCode(), 503);
        eq(post("/jsonrpc", body).statusCode(), 503);
        eq(inFlight.get(3, TimeUnit.SECONDS).statusCode(), 200);
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (srv.state() != JodooServer.State.STOPPED && System.nanoTime() < deadline)
            Thread.sleep(5);
        eq(srv.state(), JodooServer.State.STOPPED);
    }

    @Test("Given a job echo of kind echo with payload {\"text\":\"hello\"}; when I claim the job with owner w1 at time 1000; then the job state is running and lease epoch is 1; when I complete the job with owner w1 epoch 1 and result hello; then the job state is done and result is hello")
    public void leaseLifecycle() throws Exception {
        worker.pause();
        JobQueue.Job job = enqueue("echo", "echo", Map.of("text", "hello"), null, null, null);
        Env env = queue.env();
        List<JobQueue.Job> claimed = queue.claim(env, "w1", 1000L, 10, 4, 2, Map.of());
        eq(claimed.size(), 1);
        eq(claimed.get(0).state(), "running");
        eq(claimed.get(0).leaseEpoch(), 1);
        isTrue(queue.complete(env, job.id(), 1, "w1", "hello", 1000L));
        eq(queue.get(env, job.id()).state(), "done");
        eq(queue.get(env, job.id()).result(), "hello");
    }

    @Test("Given 3 jobs of kind a and 3 jobs of kind b; when I claim with global capacity 3 and per-kind capacity 2; then 3 jobs are claimed with at most 2 of each kind")
    public void slotLimits() throws Exception {
        worker.pause();
        for (int i = 0; i < 3; i++) enqueue("a", "a" + i, Map.of(), null, i, null);
        for (int i = 0; i < 3; i++) enqueue("b", "b" + i, Map.of(), null, i, null);
        List<JobQueue.Job> claimed = queue.claim(queue.env(), "w1", clock.get(), 10, 3, 2, Map.of());
        eq(claimed.size(), 3);
        numEq(claimed.stream().filter(j -> j.kind().equals("a")).count(), 2);
        numEq(claimed.stream().filter(j -> j.kind().equals("b")).count(), 1);
    }

    @Test("Given a job first of kind echo with singleton key sync-1; when I enqueue another job second of kind echo with singleton key sync-1; then the second enqueue returns the first job id and only 1 ready job exists")
    public void singletonKey() throws Exception {
        worker.pause();
        JobQueue.Job first = enqueue("echo", "first", Map.of(), null, null, "sync-1");
        Env env = queue.env();
        int second = queue.enqueue(env, "echo", "second", Map.of(), null, null, "sync-1", null, clock.get());
        eq(second, first.id());
        numEq(queue.stats(env).ready(), 1);
    }

    @Test("Given a job flaky of kind echo with max attempts 2; when I claim and retry it twice with errors; then the job state is dead and the error is recorded")
    public void retryAndDeadLetter() throws Exception {
        worker.pause();
        JobQueue.Job job = enqueue("echo", "flaky", Map.of(), 2, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        isTrue(queue.retry(env, job.id(), 1, "w1", "first error", clock.get()));
        eq(queue.get(env, job.id()).state(), "ready");
        queue.claim(env, "w1", clock.get() + 1000L, 10, 4, 2, Map.of());
        isTrue(queue.retry(env, job.id(), 2, "w1", "second error", clock.get() + 1000L));
        eq(queue.get(env, job.id()).state(), "dead");
        eq(queue.get(env, job.id()).error(), "second error");
    }

    @Test("Given a job slow of kind echo claimed by owner w1 at time 1000; when I reap expired leases at time 31000; then the job returns to ready with backoff; when I claim the job with owner w2 at time 32000; then the job lease epoch is 2 and owner is w2")
    public void reapAndReassign() throws Exception {
        worker.pause();
        JobQueue.Job job = enqueue("echo", "slow", Map.of(), 3, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", 1000L, 10, 4, 2, Map.of());
        eq(queue.reap(env, 31_000L), 1);
        eq(queue.get(env, job.id()).state(), "ready");
        eq(queue.get(env, job.id()).runAfter(), 31_500L);
        List<JobQueue.Job> claimed = queue.claim(env, "w2", 32_000L, 10, 4, 2, Map.of());
        eq(claimed.get(0).leaseEpoch(), 2);
        eq(claimed.get(0).leaseOwner(), "w2");
    }

    @Test("Given a job slow of kind echo claimed by owner w1 at time 1000; when I complete with stale epoch 99; then the completion is rejected and the job stays running")
    public void staleEpoch() throws Exception {
        worker.pause();
        JobQueue.Job job = enqueue("echo", "slow", Map.of(), 3, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", 1000L, 10, 4, 2, Map.of());
        isFalse(queue.complete(env, job.id(), 99, "w1", "stale", 1000L));
        eq(queue.get(env, job.id()).state(), "running");
    }

    @Test("Given a handler for kind upper that uppercases payload text and a job u1 of kind upper with payload {\"text\":\"jodoo\"}; when the worker ticks until the job finishes; then the job state is done and result is JODOO")
    public void handlerExecution() throws Exception {
        worker.register("upper", (env, job) ->
                String.valueOf(Json.object(job.payload()).get("text")).toUpperCase());
        JobQueue.Job job = enqueue("upper", "u1", Map.of("text", "jodoo"), null, null, null);
        worker.pause();
        worker.tick();
        awaitState(job.id(), "done");
        eq(queue.get(queue.env(), job.id()).result(), "JODOO");
        worker.resume();
    }

    @Test("Given an active cron ping on sale.order.ping with 1 day interval and a model method ping returning pong; when the worker ticks until the cron job finishes; then the cron job state is done and result is pong and the cron nextcall is advanced by 1 day")
    public void cronDispatch() throws Exception {
        mgr.addMethod("sale.order", "ping", (c, a) -> "pong");
        Env env = new Env(mgr.current(), store);
        int cronId = env.create(WorkerDefs.IR_CRON, Map.of(
                "name", "ping", "model", "sale.order", "method", "ping",
                "args", "[]", "interval_type", "days", "interval_number", 1,
                "numbercall", 1, "doall", false,
                "nextcall", Instant.ofEpochMilli(1000L).toString()));
        clock.set(2000L);
        restart(ServerConfig.defaults(), defaultWorkerConfig(true));
        worker.pause();
        worker.tick();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        JobQueue.Job cron = null;
        while (System.nanoTime() < deadline) {
            for (JobQueue.Job j : queue.all(queue.env()))
                if (Integer.valueOf(cronId).equals(j.cronId())) cron = j;
            if (cron != null && "done".equals(cron.state())) break;
            Thread.sleep(5);
        }
        notNull(cron);
        eq(cron.state(), "done");
        eq(cron.result(), "pong");
        Env after = new Env(mgr.current(), store);
        eq(Instant.parse(String.valueOf(after.read(WorkerDefs.IR_CRON, cronId, "nextcall"))),
                Instant.ofEpochMilli(2000L + 86_400_000L));
    }

    @Test("Given a job gen of kind capture claimed on generation 1; when the registry publishes a new field; and I complete the job using the captured Env; then the job completes on generation 1")
    public void generationIsolation() throws Exception {
        worker.pause();
        Env pinned = new Env(mgr.current(), store);
        int id = queue.enqueue(pinned, "capture", "gen", Map.of(), null, null, null, null, clock.get());
        queue.claim(pinned, "w1", clock.get(), 10, 4, 2, Map.of());
        mgr.addField("sale.order", FieldDef.of("x_extra", FieldType.CHAR).build());
        isTrue(mgr.generation() > pinned.reg.generation);
        isTrue(queue.complete(pinned, id, 1, "w1", "gen-1", clock.get()));
        eq(queue.get(pinned, id).state(), "done");
    }

    @Test("Given a bounded HTTP server with an attached worker; when I post to /admin with worker_stats, worker_enqueue, worker_pause and worker_resume; then the response status is 200 and contains queue, id and the expected worker state")
    public void adminWorkerEndpoints() throws Exception {
        worker.pause();
        HttpResponse<String> stats = admin("worker_stats", "");
        eq(stats.statusCode(), 200);
        isTrue(stats.body().contains("queue"));
        HttpResponse<String> enq = admin("worker_enqueue", ",\"kind\":\"echo\",\"name\":\"via-admin\"");
        eq(enq.statusCode(), 200);
        isTrue(enq.body().contains("id"));
        HttpResponse<String> paused = admin("worker_pause", "");
        eq(paused.statusCode(), 200);
        isTrue(paused.body().contains("\"state\":\"PAUSED\""));
        HttpResponse<String> resumed = admin("worker_resume", "");
        eq(resumed.statusCode(), 200);
        isTrue(resumed.body().contains("\"state\":\"RUNNING\""));
    }
}
