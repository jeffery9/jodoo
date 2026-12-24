package jodoo.core.bdd;

import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.runtime.WorkerRole;
import jodoo.core.http.WorkerSupervisor;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.Worker;
import jodoo.core.config.WorkerConfig;
import jodoo.core.worker.WorkerPool;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/worker_roles.feature. */
public class WorkerRolesBddTest {
    private RegistryManager mgr;
    private Store store;
    private AtomicLong clock;
    private HttpClient http;
    private JodooServer srv;
    private WorkerPool pool;
    private WorkerSupervisor supervisor;

    @Before
    public void setup() {
        mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        store = new MemoryStore();
        clock = new AtomicLong(1000L);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @After
    public void teardown() {
        if (supervisor != null) supervisor.stop();
        if (srv != null) srv.stop();
        if (pool != null) pool.stop();
    }

    private static WorkerConfig poolConfig(int instances, int threads, boolean cron) {
        return WorkerConfig.builder().ownerId("pool").instances(instances)
                .maxWorkers(threads).maxPerKind(instances * threads * 3)
                .pollIntervalMillis(20).leaseMillis(30_000L)
                .backoffBaseMillis(500L).maxAttempts(3).cronEnabled(cron).build();
    }

    private WorkerPool newPool(int instances, int threads) {
        pool = new WorkerPool(mgr, store, poolConfig(instances, threads, false), clock::get);
        return pool;
    }

    private WorkerSupervisor newSupervisor(boolean httpEnabled, boolean workerEnabled, int instances) {
        Properties p = new Properties();
        p.setProperty("server.httpEnabled", String.valueOf(httpEnabled));
        p.setProperty("worker.enabled", String.valueOf(workerEnabled));
        p.setProperty("worker.instances", String.valueOf(instances));
        p.setProperty("worker.cronEnabled", "false");
        p.setProperty("worker.pollIntervalMillis", "20");
        return supervisor = new WorkerSupervisor(JodooConfig.plain(p), mgr, store);
    }

    private HttpResponse<String> post(int port, String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void awaitCompleted(JobQueue q, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && q.stats(q.env()).completed() < expected) Thread.sleep(5);
        numEq(q.stats(q.env()).completed(), expected);
    }

    private static void awaitCompletedWithTicks(WorkerPool p, int expected) throws Exception {
        JobQueue q = p.queue();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && q.stats(q.env()).completed() < expected) {
            p.tick();
            Thread.sleep(10);
        }
        numEq(q.stats(q.env()).completed(), expected);
    }

    @Test("Given a worker registry; when I inspect the roles of a JodooServer and a WorkerPool; then the HTTP role kind is http and the cron role kind is cron")
    public void distinctRoleKinds() {
        RpcServer rpc = new RpcServer(mgr, store);
        JodooServer server = new JodooServer(rpc, ServerConfig.defaults());
        eq(server.kind(), WorkerRole.HTTP);
        eq(server.stats().get("kind"), WorkerRole.HTTP);
        WorkerPool p = newPool(2, 2);
        eq(p.kind(), WorkerRole.CRON);
        for (Worker w : p.members()) eq(w.kind(), WorkerRole.CRON);
    }

    @Test("Given a supervisor config with HTTP enabled and cron worker disabled; when I start the supervisor; then only the http role is active and the endpoint responds 200")
    public void httpOnlyDeployment() throws Exception {
        WorkerSupervisor s = newSupervisor(true, false, 2);
        s.start();
        isTrue(s.hasRole(WorkerRole.HTTP));
        isFalse(s.hasRole(WorkerRole.CRON));
        isNull(s.stats().get(WorkerRole.CRON));
        eq(s.roles().size(), 1);
        String body = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\",\"method\":\"search_count\",\"args\":[]}}";
        HttpResponse<String> res = post(s.http().port(), "/jsonrpc", body);
        eq(res.statusCode(), 200);
    }

    @Test("Given a supervisor config with HTTP disabled and cron worker enabled; when I start the supervisor; then only the cron role is active and a job completes")
    public void cronOnlyDeployment() throws Exception {
        WorkerSupervisor s = newSupervisor(false, true, 2);
        s.start();
        isFalse(s.hasRole(WorkerRole.HTTP));
        isTrue(s.hasRole(WorkerRole.CRON));
        isNull(s.http());
        JobQueue q = s.cron().queue();
        s.cron().register("cron_only", (env, job) -> "done");
        q.enqueue(q.env(), "cron_only", "c1", Map.of(), null, null, null, null, clock.get());
        s.cron().tick();
        awaitCompleted(q, 1);
    }

    @Test("Given a supervisor config with both roles enabled; when I start it and post worker_roles to /admin; then both role entries are returned")
    public void combinedDeploymentAdminRoles() throws Exception {
        WorkerSupervisor s = newSupervisor(true, true, 2);
        s.start();
        HttpResponse<String> res = post(s.http().port(), "/admin", "{\"action\":\"worker_roles\"}");
        eq(res.statusCode(), 200);
        Map<String, Object> body = Json.object(res.body());
        notNull(body.get(WorkerRole.HTTP));
        notNull(body.get(WorkerRole.CRON));
        eq(body.get("roles"), List.of(WorkerRole.HTTP, WorkerRole.CRON));
    }

    @Test("Given a cron worker pool with 4 instances and 2 threads each; then it reports 4 instances, 8 maxWorkers, one queue and distinct ownerIds")
    public void poolSharesQueue() {
        WorkerPool p = newPool(4, 2);
        numEq(p.stats().get("instances"), 4);
        numEq(p.stats().get("maxWorkers"), 8);
        for (Worker w : p.members()) same(w.queue(), p.queue());
        List<?> owners = (List<?>) p.stats().get("ownerIds");
        size(owners, 4);
        eq(new HashSet<>(owners).size(), 4);
    }

    @Test("Given a cron pool with 3 instances and 9 latch-gated jobs; when I tick every member; then multiple owners claim jobs and all complete")
    public void parallelClaimsAcrossInstances() throws Exception {
        WorkerPool p = newPool(3, 2);
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        Set<String> owners = ConcurrentHashMap.newKeySet();
        p.register("slow", (env, job) -> {
            if (job.leaseOwner() != null) owners.add(job.leaseOwner());
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return "ok";
        });
        p.startPaused();
        for (int i = 0; i < 9; i++)
            p.queue().enqueue(p.queue().env(), "slow", "s" + i, Map.of(),
                    null, null, null, null, clock.get());
        p.tick();
        isTrue(entered.await(5, TimeUnit.SECONDS));
        isTrue(owners.size() >= 2, "owners=" + owners);
        release.countDown();
        awaitCompletedWithTicks(p, 9);
    }

    @Test("Given a started cron pool with 2 instances; when I pause and resume it; then automatic claiming stops and resumes")
    public void pauseAndResumePool() throws Exception {
        WorkerPool p = newPool(2, 2);
        p.register("echo", (env, job) -> "ok");
        p.start();
        p.pause();
        isTrue(p.paused());
        for (Worker w : p.members()) eq(w.state(), Worker.State.PAUSED);
        int id = p.queue().enqueue(p.queue().env(), "echo", "e1", Map.of(),
                null, null, null, null, clock.get());
        Thread.sleep(120);
        eq(p.queue().get(p.queue().env(), id).state(), "ready");
        p.resume();
        p.tick();
        awaitCompleted(p.queue(), 1);
    }

    @Test("Given a started cron pool with 2 instances and a 60ms job; when I tick and immediately stop it; then all members stop and the job completes")
    public void stopDrainsInFlightJobs() throws Exception {
        WorkerPool p = newPool(2, 2);
        p.register("slow", (env, job) -> { Thread.sleep(60); return "ok"; });
        p.startPaused();
        p.queue().enqueue(p.queue().env(), "slow", "s1", Map.of(),
                null, null, null, null, clock.get());
        p.tick();
        p.stop();
        for (Worker w : p.members()) eq(w.state(), Worker.State.STOPPED);
        numEq(p.queue().stats(p.queue().env()).completed(), 1);
    }

    @Test("Given a cron pool with 3 instances; when I register a handler on the pool; then every member sees it and the built-in ir.cron handler")
    public void handlerPropagation() {
        WorkerPool p = newPool(3, 2);
        p.register("echo", (env, job) -> "ok");
        for (Worker w : p.members()) {
            List<?> handlers = (List<?>) w.stats().get("handlers");
            has(handlers, "echo");
            has(handlers, "ir.cron");
        }
    }

    @Test("Given a started cron pool with 2 instances; when I call worker_enqueue, worker_stats, worker_job and worker_roles; then the job and role stats are visible")
    public void adminActionsOnPool() throws Exception {
        WorkerPool p = newPool(2, 2);
        p.register("echo", (env, job) -> "ok");
        srv = new JodooServer(new RpcServer(mgr, store), ServerConfig.defaults(), p);
        int port = srv.start();
        String enq = post(port, "/admin", "{\"action\":\"worker_enqueue\",\"kind\":\"echo\",\"name\":\"e1\"}").body();
        numEq(Json.object(enq).get("id"), 1);
        String stats = post(port, "/admin", "{\"action\":\"worker_stats\"}").body();
        numEq(((Map<?, ?>) Json.object(stats).get("worker")).get("instances"), 2);
        String job = post(port, "/admin", "{\"action\":\"worker_job\",\"id\":1}").body();
        eq(Json.object(job).get("kind"), "echo");
        String roles = post(port, "/admin", "{\"action\":\"worker_roles\"}").body();
        eq(Json.object(roles).get("roles"), List.of(WorkerRole.HTTP, WorkerRole.CRON));
        numEq(((Map<?, ?>) Json.object(roles).get(WorkerRole.CRON)).get("instances"), 2);
    }
}
