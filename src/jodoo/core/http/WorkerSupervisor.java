package jodoo.core.http;

import jodoo.core.agent.AgentObjectiveService;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.store.Store;
import jodoo.core.runtime.RegistrySync;
import jodoo.core.runtime.WorkerRole;
import jodoo.core.config.JodooConfig;
import jodoo.core.worker.WorkerControl;
import jodoo.core.worker.WorkerPool;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Supervises jodoo's two worker roles independently:
 *
 * <ul>
 *   <li>{@link WorkerRole#HTTP} — {@link JodooServer} bounded concurrent request workers;</li>
 *   <li>{@link WorkerRole#CRON} — {@link WorkerPool} multi-instance durable job and {@code ir.cron} workers.</li>
 * </ul>
 *
 * <p>Either role can be disabled through {@code server.httpEnabled} / {@code worker.enabled},
 * allowing HTTP-only, cron-only, or combined deployments from one {@link JodooConfig}.
 * When HTTP is enabled, the cron pool is attached to {@code JodooServer} so its lifecycle
 * is drained after in-flight requests and its {@code /admin} controls remain available.</p>
 */
public final class WorkerSupervisor implements AutoCloseable {
    private final JodooServer http;
    private final WorkerControl cron;
    private final RegistrySync registrySync;
    private final List<WorkerRole> roles = new ArrayList<>();
    private final Map<String, WorkerControl> databaseWorkers = new LinkedHashMap<>();

    public WorkerSupervisor(JodooConfig config, RegistryManager manager, Store store) {
        this(config, manager, store, new RpcServer(manager, store), null);
    }

    public WorkerSupervisor(JodooConfig config, RegistryManager manager, Store store, RpcServer rpc) {
        this(config, manager, store, rpc, null);
    }

    /** Supervises both worker roles plus an optional cross-worker registry sync service. */
    public WorkerSupervisor(JodooConfig config, RegistryManager manager, Store store,
                            RpcServer rpc, RegistrySync registrySync) {
        this(config, manager, store, rpc, registrySync, null);
    }

    /** Like the full constructor, adding per-database dbfilter routing. */
    public WorkerSupervisor(JodooConfig config, RegistryManager manager, Store store,
                            RpcServer rpc, RegistrySync registrySync, DatabaseManager databases) {
        this(config, manager, store, rpc, registrySync, databases, null);
    }

    /**
     * Full constructor with an optional per-objective session factory. When AI is enabled
     * and the objective/session models exist, the cron pool claims {@code ai.agent.objective}
     * jobs and drives them through {@link AgentObjectiveService#runJob}.
     */
    public WorkerSupervisor(JodooConfig config, RegistryManager manager, Store store,
                            RpcServer rpc, RegistrySync registrySync, DatabaseManager databases,
                            BiFunction<Env, Map<String, Object>, AgentSessionService> objectiveSessions) {
        if (config == null || manager == null || store == null || rpc == null)
            throw new IllegalArgumentException("config, manager, store and rpc are required");
        this.registrySync = registrySync;
        this.cron = config.worker().enabled() ? new WorkerPool(manager, store, config.worker()) : null;
        this.http = config.server().httpEnabled()
                ? (cron == null ? new JodooServer(rpc, config.server(), null, databases)
                                : new JodooServer(rpc, config.server(), cron, databases))
                : null;
        if (cron != null && config.server().aiEnabled()
                && manager.current().model(AgentDefs.OBJECTIVE) != null
                && manager.current().model(AgentDefs.SESSION) != null) {
            BiFunction<Env, Map<String, Object>, AgentSessionService> factory =
                    objectiveSessions != null ? objectiveSessions
                            : (env, objective) -> AgentService.objectiveSessionService(
                                    env, objective, config.server());
            AgentObjectiveService.handleJobs(cron, factory);
        }
        if (cron != null && databases != null) {
            try {
                for (String name : databases.list()) {
                    DatabaseManager.Holder holder = databases.resolve(name);
                    if (holder.store() == store) continue;
                    WorkerPool pool = new WorkerPool(holder.manager(), holder.store(),
                            config.worker());
                    if (config.server().aiEnabled()
                            && holder.manager().current().model(AgentDefs.OBJECTIVE) != null
                            && holder.manager().current().model(AgentDefs.SESSION) != null) {
                        BiFunction<Env, Map<String, Object>, AgentSessionService> factory =
                                objectiveSessions != null ? objectiveSessions
                                        : (env, objective) -> AgentService.objectiveSessionService(
                                                env, objective, config.server());
                        AgentObjectiveService.handleJobs(pool, factory);
                    }
                    databaseWorkers.put(name, pool);
                }
            } catch (Exception e) {
                throw new IllegalStateException(
                        "cannot compose per-database cron workers", e);
            }
        }
        if (http != null) roles.add(http);
        if (cron != null) roles.add(cron);
    }

    public JodooServer http() { return http; }
    public WorkerControl cron() { return cron; }
    public RegistrySync registrySync() { return registrySync; }
    /** Per-database cron pools for databases other than the primary store. */
    public Map<String, WorkerControl> databaseWorkers() {
        return java.util.Collections.unmodifiableMap(databaseWorkers);
    }
    public List<WorkerRole> roles() { return List.copyOf(roles); }
    public boolean hasRole(String kind) {
        return roles.stream().anyMatch(r -> r.kind().equals(kind));
    }

    /** Starts registry sync (if present), then all enabled roles. */
    public void start() throws IOException {
        if (registrySync != null) registrySync.start();
        if (http != null) http.start();
        if (cron != null && http == null) cron.start();
        for (WorkerControl pool : databaseWorkers.values()) pool.start();
    }

    /** Drains HTTP first, then the cron roles, then stops sync polling. */
    public void stop() {
        for (WorkerControl pool : databaseWorkers.values()) pool.stop();
        if (http != null) http.stop();
        if (cron != null && http == null) cron.stop();
        if (registrySync != null) registrySync.stop();
    }

    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> kinds = new ArrayList<>();
        for (WorkerRole role : roles) {
            kinds.add(role.kind());
            out.put(role.kind(), role.stats());
        }
        out.put("roles", kinds);
        if (registrySync != null) out.put("registrySync", registrySync.stats());
        if (!databaseWorkers.isEmpty()) {
            Map<String, Object> dbs = new LinkedHashMap<>();
            for (Map.Entry<String, WorkerControl> e : databaseWorkers.entrySet())
                dbs.put(e.getKey(), e.getValue().stats());
            out.put("databases", dbs);
        }
        return out;
    }

    @Override public void close() { stop(); }
}
