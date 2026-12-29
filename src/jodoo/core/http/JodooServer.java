package jodoo.core.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpsServer;
import jodoo.core.bus.BusService;
import jodoo.core.bus.WebSocketServer;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.ServerConfig;
import jodoo.core.integration.Neutralization;
import jodoo.core.store.Json;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.WorkerRole;
import jodoo.core.worker.WorkerAdmin;
import jodoo.core.worker.WorkerControl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bounded HTTP server around {@link RpcServer}: admission permits, body limits,
 * request timeout, request IDs, readiness probes and graceful draining.
 * No {@code main} entry point is shipped; the host starts and stops the server.
 */
public final class JodooServer implements WorkerRole {
    public enum State { NEW, RUNNING, DRAINING, STOPPED }

    /** Request-level keys that can change without restarting ports, TLS, auth or pools. */
    public static final java.util.Set<String> LIVE_RELOAD_KEYS = java.util.Set.of(
            "server.permitWaitMillis", "server.requestTimeoutMillis", "server.drainTimeoutMillis",
            "server.maxBodyBytes", "bus.longPollTimeoutMillis",
            "ai.enabled", "ai.provider.endpoint", "ai.provider.model", "ai.provider.apiKey",
            "ai.provider.timeoutMillis", "ai.maxIterations");

    private final RpcServer rpc;
    private final DatabaseManager databases;
    private volatile ServerConfig config;
    private volatile JodooConfig.Reloadable reloadable;
    private volatile WebhookIngestor webhookIngestor;
    private final WorkerControl worker;
    private final WorkerAdmin workerAdmin;
    private final Semaphore connections;
    private final Semaphore requests;
    private final ExecutorService acceptPool;
    private final ExecutorService dispatchPool;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicInteger activeRequests = new AtomicInteger();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong timedOut = new AtomicLong();
    private final Object drainLock = new Object();
    private HttpServer http;
    private WebSocketServer websocket;
    private int port;

    public JodooServer(RpcServer rpc) { this(rpc, ServerConfig.defaults(), null); }
    public JodooServer(RpcServer rpc, ServerConfig config) { this(rpc, config, null); }

    /** Attaches a worker or worker pool whose lifecycle is started and drained with the server. */
    public JodooServer(RpcServer rpc, ServerConfig config, WorkerControl worker) {
        this(rpc, config, worker, null);
    }

    /** Like the worker constructor, adding per-database dbfilter routing (R19/R20). */
    public JodooServer(RpcServer rpc, ServerConfig config, WorkerControl worker,
                       DatabaseManager databases) {
        if (rpc == null || config == null) throw new IllegalArgumentException("rpc and config are required");
        this.rpc = rpc.withAuth("user".equals(config.authMode())
                ? new SessionStore(config.sessionTimeoutMillis(), config.tlsEnabled()) : null,
                config.authMode()).withAi(config).withApiTokens(config.apiTokensEnabled());
        if (config.busEnabled()) {
            this.rpc.enableBus();
            this.rpc.withBusLongPollTimeout(config.busLongPollTimeoutMillis());
        }
        this.databases = databases;
        if (databases != null) databases.withSessionAccess(
                cookie -> {
                    SessionStore.Session s = this.rpc.sessions() == null ? null
                            : this.rpc.sessions().get(SessionStore.sessionId(cookie));
                    return s == null ? null : String.valueOf(s.context().get("db"));
                },
                this.rpc::sessionUid);
        this.config = config;
        this.worker = worker;
        this.workerAdmin = worker == null ? null : new WorkerAdmin(worker);
        this.connections = new Semaphore(config.maxConnections(), true);
        this.requests = new Semaphore(config.maxRequests(), true);
        ThreadFactory factory = namedThreads("jodoo-http");
        this.acceptPool = new ThreadPoolExecutor(config.workers(), config.workers(), 0L,
                TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(config.maxRequests() * 4),
                factory, new ThreadPoolExecutor.AbortPolicy());
        this.dispatchPool = new ThreadPoolExecutor(config.maxRequests(), config.maxRequests(), 0L,
                TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(config.maxRequests() * 2),
                namedThreads("jodoo-dispatch"), new ThreadPoolExecutor.AbortPolicy());
    }

    private static ThreadFactory namedThreads(String prefix) {
        AtomicInteger index = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + index.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    /** Starts listening and returns the bound port (ephemeral when configured with port 0). */
    public synchronized int start() throws IOException {
        if (state.get() != State.NEW) throw new IllegalStateException("server already started: " + state.get());
        try {
            http = config.tlsEnabled()
                    ? HttpsServer.create(new InetSocketAddress(config.host(), config.port()),
                            config.maxConnections())
                    : HttpServer.create(new InetSocketAddress(config.host(), config.port()),
                            config.maxConnections());
            if (config.tlsEnabled()) configureTls((HttpsServer) http);
            if (config.directDispatch()) {
                http.setExecutor(task -> {
                    try { acceptPool.execute(task); }
                    catch (RejectedExecutionException e) {
                        // During drain the pool is shut down; still answer with 503 rather than drop the socket.
                        new Thread(task, "jodoo-http-drain").start();
                    }
                });
            }
            http.createContext("/jsonrpc", this::accept);
            http.createContext("/admin", this::accept);
            http.createContext("/health", this::accept);
            http.createContext("/health/live", this::accept);
            http.createContext("/health/ready", this::accept);
            http.createContext("/web", this::accept);
            http.createContext("/longpolling", this::accept);
            http.createContext("/", this::accept);
            if (config.busEnabled()) {
                BusService bus = rpc.bus();
                websocket = new WebSocketServer(bus, rpc.sessions(), config.authMode(),
                        config.host(), config.busPort(), config.busMaxConnections(),
                        config.busMaxFrameBytes(), config.busPingIntervalMillis());
                websocket.start();
                rpc.withBusPort(websocket.port());
            }
            if (worker != null) worker.start();
            http.start();
            port = http.getAddress().getPort();
            state.set(State.RUNNING);
            return port;
        } catch (IOException | RuntimeException e) {
            if (websocket != null) websocket.stop();
            http = null;
            if (worker != null) worker.stop();
            state.set(State.STOPPED);
            throw e;
        }
    }

    private void configureTls(HttpsServer https) {
        jodoo.core.config.TlsCredentials credentials = jodoo.core.config.TlsCredentials.load(config);
        https.setHttpsConfigurator(new HttpsConfigurator(credentials.sslContext()));
    }

    @Override public String kind() { return WorkerRole.HTTP; }
    public int port() { return port; }
    public int busPort() { return websocket == null ? 0 : websocket.port(); }
    public State state() { return state.get(); }
    public ServerConfig config() { return config; }

    /** Opt-in R41 webhook ingress; the route returns 404 until an ingestor is attached. */
    public JodooServer withWebhookIngestor(WebhookIngestor ingestor) {
        if (ingestor == null) throw new IllegalArgumentException("webhook ingestor is required");
        this.webhookIngestor = ingestor;
        return this;
    }

    /** Attaches a reloadable config source; only request-level keys may change live. */
    public JodooServer withReloadable(JodooConfig.Reloadable reloadable) {
        if (reloadable == null) throw new IllegalArgumentException("reloadable is required");
        this.reloadable = reloadable.withValidator(JodooServer::liveSafeChange);
        return this;
    }

    /** Publishes a changed file snapshot when all modified keys are live-reloadable. */
    public JodooConfig.Reloadable.Result reloadConfigIfChanged() {
        JodooConfig.Reloadable holder = reloadable;
        if (holder == null) return null;
        JodooConfig.Reloadable.Result result = holder.reloadIfChanged();
        if (result.status() == JodooConfig.Reloadable.Status.RELOADED) {
            config = result.config().server();
            rpc.withAi(config);
            rpc.withBusLongPollTimeout(config.busLongPollTimeoutMillis());
        }
        return result;
    }

    private static boolean liveSafeChange(JodooConfig candidate, JodooConfig previous) {
        if (candidate == null || previous == null) return false;
        Properties next = candidate.toProperties();
        Properties old = previous.toProperties();
        java.util.Set<String> keys = new java.util.LinkedHashSet<>(next.stringPropertyNames());
        keys.addAll(old.stringPropertyNames());
        for (String key : keys)
            if (!java.util.Objects.equals(next.getProperty(key), old.getProperty(key))
                    && !LIVE_RELOAD_KEYS.contains(key)) return false;
        return true;
    }

    /** Stops accepting new requests, drains in-flight requests, then stops the attached worker. */
    public void stop() {
        State prev = state.getAndUpdate(s -> s == State.RUNNING ? State.DRAINING : s);
        if (prev != State.RUNNING) {
            if (prev == State.NEW) state.set(State.STOPPED);
            return;
        }
        draining.set(true);
        acceptPool.shutdown();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.drainTimeoutMillis());
        synchronized (drainLock) {
            while (activeRequests.get() > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) break;
                try { drainLock.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining))); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        if (http != null) http.stop(0);
        if (websocket != null) websocket.stop();
        acceptPool.shutdownNow();
        dispatchPool.shutdownNow();
        if (worker != null) worker.stop();
        state.set(State.STOPPED);
    }

    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind());
        out.put("state", state.get());
        out.put("port", port);
        out.put("generation", Json.object(rpc.handleHealth().json()).get("generation"));
        out.put("activeRequests", activeRequests.get());
        out.put("availableConnections", connections.availablePermits());
        out.put("availableRequests", requests.availablePermits());
        out.put("maxConnections", config.maxConnections());
        out.put("maxRequests", config.maxRequests());
        out.put("acceptThreads", config.workers());
        out.put("dispatchThreads", config.maxRequests());
        out.put("directDispatch", config.directDispatch());
        out.put("completed", completed.get());
        out.put("failed", failed.get());
        out.put("rejected", rejected.get());
        out.put("timedOut", timedOut.get());
        if (worker != null) out.put("worker", worker.stats());
        if (config.busEnabled()) {
            out.put("busEnabled", true);
            out.put("busPort", busPort());
            out.put("busConnections", websocket == null ? 0 : websocket.connectionCount());
        }
        return out;
    }

    private void accept(HttpExchange ex) throws IOException {
        if (reloadable != null) reloadConfigIfChanged();
        if (state.get() != State.RUNNING || !connections.tryAcquire()) {
            rejected.incrementAndGet();
            error(ex, 503, "server unavailable or connection limit reached");
            return;
        }
        if (config.directDispatch()) {
            try { serve(ex); }
            finally { connections.release(); }
            return;
        }
        try {
            acceptPool.execute(() -> {
                try { serve(ex); }
                finally { connections.release(); }
            });
        } catch (RejectedExecutionException e) {
            connections.release();
            rejected.incrementAndGet();
            error(ex, 503, "accept queue full");
        }
    }

    private void serve(HttpExchange ex) {
        String requestId = "req-" + sequence.incrementAndGet();
        ex.getResponseHeaders().set("X-Request-Id", requestId);
        activeRequests.incrementAndGet();
        AtomicBoolean responded = new AtomicBoolean(false);
        try {
            if (draining.get() || state.get() != State.RUNNING) {
                rejected.incrementAndGet();
                error(ex, responded, 503, "server draining");
                return;
            }
            if (!requests.tryAcquire()
                    && !requests.tryAcquire(config.permitWaitMillis(), TimeUnit.MILLISECONDS)) {
                rejected.incrementAndGet();
                error(ex, responded, 503, "request permit timeout");
                return;
            }
            try {
                String path = ex.getRequestURI().getPath();
                String cookie = ex.getRequestHeaders().getFirst("Cookie");
                String authorization = ex.getRequestHeaders().getFirst("Authorization");
                Map<String, String> requestHeaders = requestHeaders(ex.getRequestHeaders());
                String remoteAddress = remoteAddress(ex);
                if (path.startsWith("/webhook/")) {
                    if (!config.webhooksEnabled()) {
                        error(ex, responded, 404, "webhooks not enabled");
                        return;
                    }
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        error(ex, responded, 405, "method not allowed");
                        return;
                    }
                    String webhookBody = readBody(ex, responded);
                    if (!responded.get())
                        reply(ex, responded, webhook(path, webhookBody, ex.getRequestHeaders()));
                    return;
                }
                if (path.startsWith("/longpolling")) {
                    if (!config.busEnabled()) {
                        error(ex, responded, 404, "bus not enabled");
                        return;
                    }
                    String body = "POST".equalsIgnoreCase(ex.getRequestMethod())
                            ? readBody(ex, responded) : null;
                    if (!responded.get())
                        reply(ex, responded, rpc.handleLongPoll(body, cookie,
                                config.busLongPollTimeoutMillis()));
                    return;
                }
                if (path.startsWith("/report/")) {
                    reply(ex, responded, web(ex.getRequestMethod(), path,
                            ex.getRequestURI().getRawQuery(), null, cookie, requestHeaders));
                    return;
                }
                if (path.startsWith("/web")) {
                    String body = "POST".equalsIgnoreCase(ex.getRequestMethod())
                            ? readBody(ex, responded) : null;
                    if (body == null && !responded.get()) {
                        // GET/HEAD or an already-rejected oversized POST body.
                        reply(ex, responded, web(
                                ex.getRequestMethod(), path, ex.getRequestURI().getRawQuery(), null,
                                cookie, requestHeaders, remoteAddress));
                    } else if (body != null) {
                        reply(ex, responded, web(
                                ex.getRequestMethod(), path, ex.getRequestURI().getRawQuery(), body,
                                cookie, requestHeaders, remoteAddress));
                    }
                    return;
                }
                if (!path.startsWith("/jsonrpc") && !path.startsWith("/admin")
                        && !path.startsWith("/health")) {
                    String body = "POST".equalsIgnoreCase(ex.getRequestMethod())
                            ? readBody(ex, responded) : null;
                    if (!responded.get()) {
                        reply(ex, responded, rpc.handleController(
                                ex.getRequestMethod(), path, ex.getRequestURI().getRawQuery(), body,
                                cookie, requestHeaders));
                    }
                    return;
                }
                if ("GET".equalsIgnoreCase(ex.getRequestMethod()) || "HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                    RpcServer.Reply reply = health(path);
                    reply(ex, responded, reply);
                    return;
                }
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    error(ex, responded, 405, "method not allowed");
                    return;
                }
                String body = switch (path) {
                    case "/jsonrpc", "/admin" -> readBody(ex, responded);
                    default -> null;
                };
                if (body == null) {
                    if (!responded.get()) error(ex, responded, 404, "unknown route");
                    return;
                }
                if (config.directDispatch()) {
                    // High-throughput mode: execute on the accept worker with no Future/get handoff.
                    // Soft request cancellation is disabled; admission permits still bound concurrency.
                    try {
                        RpcServer.Reply r = path.equals("/jsonrpc")
                                ? jsonRpc(body, cookie, authorization)
                                : admin(body, cookie, authorization);
                        reply(ex, responded, r);
                    } catch (Exception e) {
                        failed.incrementAndGet();
                        error(ex, responded, 400, String.valueOf(e.getMessage()));
                    }
                } else {
                    Callable<RpcServer.Reply> task = path.equals("/jsonrpc")
                            ? () -> jsonRpc(body, cookie, authorization)
                            : () -> admin(body, cookie, authorization);
                    Future<RpcServer.Reply> future = dispatchPool.submit(task);
                    try {
                        RpcServer.Reply reply = future.get(config.requestTimeoutMillis(), TimeUnit.MILLISECONDS);
                        reply(ex, responded, reply);
                    } catch (TimeoutException e) {
                        future.cancel(true);
                        timedOut.incrementAndGet();
                        error(ex, responded, 504, "request timeout");
                    } catch (ExecutionException e) {
                        failed.incrementAndGet();
                        error(ex, responded, 400, String.valueOf(e.getCause().getMessage()));
                    }
                }
            } catch (RejectedExecutionException e) {
                rejected.incrementAndGet();
                error(ex, responded, 503, "dispatch capacity reached");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed.incrementAndGet();
                error(ex, responded, 503, "request interrupted");
            } finally {
                requests.release();
            }
        } catch (Exception e) {
            failed.incrementAndGet();
            try { error(ex, responded, 400, String.valueOf(e.getMessage())); }
            catch (IOException ignored) { }
        } finally {
            activeRequests.decrementAndGet();
            if (draining.get()) synchronized (drainLock) { drainLock.notifyAll(); }
        }
    }

    private RpcServer.Reply health(String path) {
        return switch (path) {
            case "/health" -> {
                Map<String, Object> out = Json.object(rpc.handleHealth().json());
                out.put("state", state.get());
                out.put("activeRequests", activeRequests.get());
                if (worker != null) out.put("worker", worker.stats());
                yield new RpcServer.Reply(200, Json.stringify(out));
            }
            case "/health/live" -> state.get() == State.STOPPED
                    ? new RpcServer.Reply(503, "{\"status\":\"stopped\"}")
                    : new RpcServer.Reply(200, "{\"status\":\"alive\"}");
            case "/health/ready" -> state.get() == State.RUNNING
                    ? new RpcServer.Reply(200, "{\"status\":\"ready\"}")
                    : new RpcServer.Reply(503, "{\"status\":\"draining\"}");
            default -> new RpcServer.Reply(404, "{\"error\":\"unknown route\"}");
        };
    }

    /** Bounded, credential-free admission for the R41 webhook route. */
    private RpcServer.Reply webhook(String path, String body, Headers headers) {
        WebhookIngestor ingestor = webhookIngestor;
        if (ingestor == null) return new RpcServer.Reply(404, "{\"error\":\"unknown route\"}");
        String rawId = path.substring("/webhook/".length());
        if (!rawId.matches("[0-9]{1,9}")) return badWebhook("invalid webhook endpoint");
        String timestamp = headers.getFirst("X-Jodoo-Timestamp");
        String nonce = headers.getFirst("X-Jodoo-Nonce");
        if (timestamp == null || !timestamp.matches("[0-9]{1,18}")
                || nonce == null || !nonce.matches("[A-Za-z0-9_.:-]{1,64}"))
            return badWebhook("invalid webhook replay headers");
        String authorization = headers.getFirst("Authorization");
        try { Neutralization.assertInboundAllowedConfig("message.webhook"); }
        catch (Neutralization.NeutralizedException e) {
            return new RpcServer.Reply(403, Json.stringify(Map.of("error", "neutralized")));
        }
        if (rpc.apiTokensEnabled()) {
            Integer uid = rpc.authenticatedUid(null, authorization, "/webhook");
            if (uid == null || uid < 0)
                return new RpcServer.Reply(401, Json.stringify(
                        Map.of("error", "authentication required")));
        }
        try {
            return ingestor.ingest(Integer.parseInt(rawId), body,
                    headers.getFirst("X-Jodoo-Signature"), Long.parseLong(timestamp),
                    nonce, authorization);
        } catch (Neutralization.NeutralizedException e) {
            return new RpcServer.Reply(403, Json.stringify(Map.of("error", "neutralized")));
        } catch (IllegalArgumentException e) {
            return badWebhook(e.getMessage());
        } catch (Exception e) {
            return badWebhook("webhook ingest failed");
        }
    }

    private static RpcServer.Reply badWebhook(String message) {
        String safe = message == null || message.isBlank() ? "invalid webhook request" : message;
        if (safe.length() > 128) safe = safe.substring(0, 128);
        return new RpcServer.Reply(400, Json.stringify(Map.of("error", safe)));
    }

    private RpcServer.Reply web(String method, String path, String query, String body, String cookie) {
        return web(method, path, query, body, cookie, Map.of());
    }

    private RpcServer.Reply web(String method, String path, String query, String body, String cookie,
                                Map<String, String> headers) {
        return web(method, path, query, body, cookie, headers, null);
    }

    private RpcServer.Reply web(String method, String path, String query, String body, String cookie,
                                Map<String, String> headers, String remoteAddress) {
        if (databases == null)
            return rpc.handleWeb(method, path, query, body, cookie, headers, remoteAddress);
        return databases.dispatch(method, path, query, body, cookie,
                target -> target.handleWeb(method, path, query, body, cookie, headers,
                        remoteAddress));
    }

    private static Map<String, String> requestHeaders(Headers headers) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty())
                continue;
            out.put(entry.getKey(), entry.getValue().get(0));
        }
        return out;
    }

    private static String remoteAddress(HttpExchange ex) {
        return ex.getRemoteAddress() == null || ex.getRemoteAddress().getAddress() == null
                ? null : ex.getRemoteAddress().getAddress().getHostAddress();
    }

    private RpcServer.Reply jsonRpc(String body, String cookie, String authorization) {
        if (databases == null) return rpc.handleJsonRpc(body, cookie, authorization);
        return databases.dispatch("POST", "/jsonrpc", null, body, cookie,
                target -> target.handleJsonRpc(body, cookie, authorization));
    }

    private RpcServer.Reply admin(String body, String cookie, String authorization) {
        if (databases == null) return admin(body, cookie, authorization, rpc);
        return databases.dispatch("POST", "/admin", null, body, cookie,
                target -> admin(body, cookie, authorization, target));
    }

    private RpcServer.Reply admin(String body, String cookie, String authorization,
                                  RpcServer target) {
        if ("user".equals(config.authMode()) || authorization != null) {
            Integer uid = target.authenticatedUid(cookie, authorization, "/admin");
            if (uid == null || uid != jodoo.core.orm.Env.SUPERUSER_ID)
                return new RpcServer.Reply(401, Json.stringify(Map.of("error", "authentication required")));
        }
        Map<String, Object> req = null;
        try { req = Json.object(body); }
        catch (Exception ignored) { }
        if (req != null && "worker_roles".equals(req.get("action"))) {
            Map<String, Object> out = new LinkedHashMap<>();
            java.util.List<String> kinds = new java.util.ArrayList<>(java.util.List.of(WorkerRole.HTTP));
            out.put(WorkerRole.HTTP, stats());
            if (worker != null) {
                kinds.add(worker.kind());
                out.put(worker.kind(), worker.stats());
            }
            out.put("roles", kinds);
            return new RpcServer.Reply(200, Json.stringify(out));
        }
        if (workerAdmin != null && req != null) {
            try {
                String action = req.get("action") == null ? "" : String.valueOf(req.get("action"));
                if (workerAdmin.supports(action))
                    return new RpcServer.Reply(200, Json.stringify(workerAdmin.handle(action, req)));
            } catch (Exception e) {
                return new RpcServer.Reply(400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
            }
        }
        return target.handleAdmin(body, cookie, authorization);
    }

    private String readBody(HttpExchange ex, AtomicBoolean responded) throws IOException {
        long size = -1;
        String declared = ex.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                size = Long.parseLong(declared);
            } catch (NumberFormatException e) {
                error(ex, responded, 400, "invalid Content-Length");
                return null;
            }
            if (size < 0) {
                error(ex, responded, 400, "invalid Content-Length");
                return null;
            }
            if (size > config.maxBodyBytes()) {
                error(ex, responded, 413, "request body too large");
                return null;
            }
        }
        try (InputStream is = ex.getRequestBody()) {
            if (size >= 0) {
                if (size > Integer.MAX_VALUE) {
                    error(ex, responded, 413, "request body too large");
                    return null;
                }
                int len = (int) size;
                byte[] buf = is.readNBytes(len);
                if (buf.length != len) {
                    error(ex, responded, 400, "incomplete request body");
                    return null;
                }
                return new String(buf, StandardCharsets.UTF_8);
            }
            byte[] buf = new byte[8192];
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            int total = 0;
            int n;
            while ((n = is.read(buf)) >= 0) {
                total += n;
                if (total > config.maxBodyBytes()) {
                    error(ex, responded, 413, "request body too large");
                    return null;
                }
                bytes.write(buf, 0, n);
            }
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }

    private void reply(HttpExchange ex, AtomicBoolean responded, RpcServer.Reply reply)
            throws IOException {
        if (!responded.compareAndSet(false, true)) return;
        if (reply.status() < 400) completed.incrementAndGet();
        send(ex, reply.status(), reply.bytes(), reply.contentType(), reply.headers());
    }

    private static void error(HttpExchange ex, AtomicBoolean responded, int code, String message)
            throws IOException {
        if (!responded.compareAndSet(false, true)) return;
        send(ex, code, Json.stringify(Map.of("error", message)));
    }

    private static void error(HttpExchange ex, int code, String message) throws IOException {
        send(ex, code, Json.stringify(Map.of("error", message)));
    }

    private static void send(HttpExchange ex, int code, String json) throws IOException {
        send(ex, code, json, null);
    }

    private static void send(HttpExchange ex, int code, String json, String contentType)
            throws IOException {
        send(ex, code, json.getBytes(StandardCharsets.UTF_8), contentType);
    }

    private static void send(HttpExchange ex, int code, byte[] bytes, String contentType)
            throws IOException {
        send(ex, code, bytes, contentType, Map.of());
    }

    private static void send(HttpExchange ex, int code, byte[] bytes, String contentType,
                             Map<String, String> headers)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type",
                contentType == null ? "application/json; charset=utf-8" : contentType);
        if (headers != null)
            for (Map.Entry<String, String> header : headers.entrySet())
                if (header.getKey() != null && header.getValue() != null)
                    ex.getResponseHeaders().set(header.getKey(), header.getValue());
        if (code == 503) ex.getResponseHeaders().set("Connection", "close");
        try {
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
        } catch (IOException ignored) {
            // The client may have closed the connection before the response was written.
        }
    }
}
