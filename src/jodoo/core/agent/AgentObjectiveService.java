package jodoo.core.agent;

import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AutomationHook;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.BusNotificationHook;
import jodoo.core.meta.CallContext;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.WorkerControl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * R49 autonomous agent-user objectives and event-driven execution. Business events are
 * normalized into deduplicated {@code jodoo.job} rows, which drive durable R46 sessions
 * on the R47 delegated ACL intersection. Completion is asserted from business state plus
 * R48 rule/record evidence, never from model text; total budgets, generation pinning and
 * neutralization bound every step.
 */
public final class AgentObjectiveService {
    public static final String JOB_KIND = "ai.agent.objective";
    public static final String SKIP_FLAG = "skip_agent_trigger";
    public static final int MAX_DEPTH = 3;
    public static final int MAX_OBJECTIVES = 32;
    private static final int MAX_IDS = 32;
    private static final int MAX_FIELDS = 32;
    private static final int MAX_STATE_CHARS = 4_096;
    private static final ThreadLocal<AtomicInteger> DEPTH =
            ThreadLocal.withInitial(AtomicInteger::new);

    private AgentObjectiveService() {}

    public record TriggerResult(int matched, List<Integer> jobIds, boolean skipped) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("matched", matched);
            out.put("job_ids", jobIds);
            out.put("skipped", skipped);
            return out;
        }
    }

    /** Normalizes one business event into at most one durable job per matching objective. */
    public static TriggerResult onEvent(Env env, JobQueue queue, String event, String model,
                                        Collection<Integer> ids, Set<String> fields, long now)
            throws Exception {
        if (env == null || queue == null)
            throw new IllegalArgumentException("env and JobQueue are required");
        if (Boolean.TRUE.equals(env.context().get(SKIP_FLAG))
                || Boolean.TRUE.equals(env.context().get("skip_automation"))
                || Boolean.TRUE.equals(env.context().get("skip_webhook_events")))
            return new TriggerResult(0, List.of(), true);
        Neutralization.assertEgressAllowed(env, "ai.objective.trigger");
        if (event == null || event.isBlank() || model == null || model.isBlank())
            return new TriggerResult(0, List.of(), false);
        AtomicInteger current = DEPTH.get();
        if (current.incrementAndGet() > MAX_DEPTH) {
            current.decrementAndGet();
            return new TriggerResult(0, List.of(), true);
        }
        try {
            Env sys = new Env(env.reg, env.store);
            if (sys.reg.model(AgentDefs.OBJECTIVE) == null)
                return new TriggerResult(0, List.of(), false);
            List<Map<String, Object>> rows = sys.searchRead(AgentDefs.OBJECTIVE,
                    List.of(List.of("active", "=", true)), List.of());
            List<Integer> jobIds = new ArrayList<>();
            int count = 0;
            for (Map<String, Object> objective : rows) {
                if (count >= MAX_OBJECTIVES) break;
                if (!matches(objective, event, model, fields, sys.reg.generation)) continue;
                count++;
                List<Integer> boundedIds = boundedIds(ids);
                List<String> boundedFields = boundedFields(fields);
                String key = "objective:" + objective.get("id") + ":" + event + ":" + model
                        + ":" + boundedIds + ":" + boundedFields;
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("objective_id", objective.get("id"));
                payload.put("event", event);
                payload.put("model", model);
                payload.put("ids", boundedIds);
                payload.put("fields", boundedFields);
                payload.put("generation", sys.reg.generation);
                jobIds.add(queue.enqueue(sys, JOB_KIND, String.valueOf(objective.get("name")),
                        payload, 3, 10, key, null, now));
            }
            return new TriggerResult(jobIds.size(), List.copyOf(jobIds), false);
        } finally {
            current.decrementAndGet();
            if (current.get() == 0) DEPTH.remove();
        }
    }

    /** Drives a claimed objective job to completion, human takeover or bounded pause. */
    public static Map<String, Object> runJob(Env env, JobQueue queue, JobQueue.Job job,
                                             AgentSessionService sessions, long now)
            throws Exception {
        return runJob(env, queue, job, sessions, null, now);
    }

    /** Variant allowing an injected human ACL for delegated-intersection verification. */
    public static Map<String, Object> runJob(Env env, JobQueue queue, JobQueue.Job job,
                                             AgentSessionService sessions,
                                             AccessControl humanControl, long now)
            throws Exception {
        if (env == null || queue == null || job == null || sessions == null)
            throw new IllegalArgumentException("env, JobQueue, job and sessions are required");
        Env sys = new Env(env.reg, env.store);
        Map<String, Object> payload = Json.object(job.payload());
        int objectiveId = num(payload.get("objective_id"));
        Map<String, Object> objective = objectiveId <= 0 ? null
                : sys.store.get(AgentDefs.OBJECTIVE, objectiveId);
        if (objective == null || !Boolean.TRUE.equals(objective.get("active"))
                || num(objective.get("generation")) != env.reg.generation
                || num(payload.get("generation")) != env.reg.generation) {
            queue.fail(sys, job.id(), job.leaseEpoch(), job.leaseOwner(),
                    "objective unavailable or generation mismatch", now);
            return outcome("dead", 0, false, Map.of("reason", "objective unavailable"));
        }
        String agent = str(objective.get("agent"));
        AiAgentSpec spec = AgentRoleService.role(env, agent);
        if (spec == null) {
            queue.fail(sys, job.id(), job.leaseEpoch(), job.leaseOwner(),
                    "agent role unavailable: " + agent, now);
            return outcome("dead", objectiveId, false, Map.of("reason", "role unavailable"));
        }
        int agentUid = AgentRoleService.provision(env, spec);
        int onBehalfOfUid = num(objective.get("on_behalf_of_uid"));
        Env business = AgentRoleService.delegatedEnv(env, agentUid, onBehalfOfUid, humanControl);
        String envelopeId = job.singletonKey() == null ? "objective:" + objectiveId
                : job.singletonKey();
        AgentSessionService.Session session = findSession(sys, objectiveId, envelopeId);
        if (session == null) {
            session = createSession(business, objective, payload, sessions, envelopeId, now);
        }
        int maxSteps = Math.max(2, Math.min(num(objective.get("max_iterations")), 64) + 2);
        String status = "running";
        int lastIteration = -1;
        for (int i = 0; i < maxSteps; i++) {
            long stepNow = now + i;
            AgentSessionService.StepResult step = sessions.advance(business, session.id(),
                    "objective-driver", stepNow, 30_000L);
            status = step.state();
            Map<String, Object> asserted = assertCompletion(business, objective);
            if (Boolean.TRUE.equals(asserted.get("completed"))) {
                status = "done";
                break;
            }
            if (!"running".equals(status)) break;
            if (step.iterations() == lastIteration) {
                status = "paused";
                break;
            }
            lastIteration = step.iterations();
        }
        Map<String, Object> completion = assertCompletion(business, objective);
        boolean completed = Boolean.TRUE.equals(completion.get("completed"));
        if (completed) {
            markDone(sys, session.id());
            queue.complete(sys, job.id(), job.leaseEpoch(), job.leaseOwner(),
                    Json.stringify(Map.of("session_id", session.id(), "completed", true,
                            "evidence", completion.get("evidence"))), now);
            return outcome("done", session.id(), true, completion.get("evidence"));
        }
        if ("awaiting_human".equals(status))
            return outcome("awaiting_human", session.id(), false, completion.get("evidence"));
        if ("dead_letter".equals(String.valueOf(objective.get("handoff_policy")))
                && ("paused".equals(status) || "error".equals(status)
                    || "timeout".equals(status) || "max_iterations".equals(status))) {
            queue.fail(sys, job.id(), job.leaseEpoch(), job.leaseOwner(),
                    "objective budget or guard exhausted", now);
            return outcome("dead", session.id(), false, completion.get("evidence"));
        }
        return outcome("paused", session.id(), false, completion.get("evidence"));
    }

    /** Asserts completion from business state and R48 rule/record evidence, never model text. */
    public static Map<String, Object> assertCompletion(Env env, Map<String, Object> objective) {
        String model = str(objective.get("completion_model"));
        Object rawDomain = objective.get("completion_domain");
        List<Object> domain = null;
        if (rawDomain instanceof List<?> list) {
            domain = new ArrayList<>(list);
        } else if (rawDomain instanceof String s && !s.isBlank()) {
            try {
                Object parsed = Json.parse(s);
                if (parsed instanceof List<?> list) domain = new ArrayList<>(list);
            } catch (RuntimeException ignored) {
                // Invalid completion assertions are reported as unknown, never guessed.
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("completed", false);
        out.put("unknown", false);
        out.put("generation", env.reg.generation);
        if (model == null || model.isBlank() || domain == null || domain.isEmpty()) {
            out.put("unknown", true);
            out.put("reason", "no verifiable completion assertion");
            return out;
        }
        Map<String, Object> snap = RuleSnapshotService.snapshot(env, model);
        if (Boolean.TRUE.equals(snap.get("unknown"))) {
            out.put("unknown", true);
            out.put("reason", snap.get("reason"));
            out.put("evidence", snap.get("evidence"));
            return out;
        }
        List<Integer> matched = env.search(model, domain);
        List<Object> evidence = new ArrayList<>();
        evidence.add(Map.of("model", model, "key", "completion_domain",
                "generation", env.reg.generation));
        if (matched.isEmpty()) {
            if (snap.get("acl") instanceof Map<?, ?> acl && acl.get("source") != null)
                evidence.add(acl.get("source"));
            out.put("evidence", evidence);
            return out;
        }
        for (int id : matched) {
            Map<String, Object> explained = RuleSnapshotService.explain(env, model, id);
            if (explained.get("record_source") instanceof Map<?, ?> recordSource)
                evidence.add(recordSource);
            if (explained.get("evidence") instanceof List<?> list) {
                for (Object item : list) {
                    if (evidence.size() >= RuleSnapshotService.MAX_EVIDENCE) break;
                    if (item instanceof Map<?, ?> m
                            && String.valueOf(m.get("key")).startsWith("field:")) continue;
                    evidence.add(item);
                }
            }
            if (evidence.size() >= RuleSnapshotService.MAX_EVIDENCE) break;
        }
        if (snap.get("evidence") instanceof List<?> list) {
            for (Object item : list) {
                if (evidence.size() >= RuleSnapshotService.MAX_EVIDENCE) break;
                evidence.add(item);
            }
        }
        out.put("completed", true);
        out.put("matched_ids", matched);
        out.put("evidence", evidence);
        return out;
    }

    /** Registers the durable objective job handler on a worker pool for automatic claiming. */
    public static WorkerControl handleJobs(WorkerControl worker,
            java.util.function.BiFunction<Env, Map<String, Object>, AgentSessionService> sessions) {
        if (worker == null || sessions == null)
            throw new IllegalArgumentException("worker and session factory are required");
        JobQueue queue = worker.queue();
        worker.register(JOB_KIND, (env, job) -> {
            Map<String, Object> payload = Json.object(job.payload());
            int objectiveId = num(payload.get("objective_id"));
            Env sys = new Env(env.reg, env.store);
            Map<String, Object> objective = objectiveId <= 0 ? null
                    : sys.store.get(AgentDefs.OBJECTIVE, objectiveId);
            AgentSessionService service = sessions.apply(env,
                    objective == null ? Map.of() : objective);
            if (service == null) {
                queue.fail(sys, job.id(), job.leaseEpoch(), job.leaseOwner(),
                        "agent session service unavailable", System.currentTimeMillis());
                return Json.stringify(Map.of("status", "dead",
                        "reason", "agent session service unavailable"));
            }
            return Json.stringify(runJob(env, queue, job, service,
                    System.currentTimeMillis()));
        });
        return worker;
    }

    /** AutomationHook joining the deterministic chain: automation → webhooks → agent triggers. */
    public static AgentTriggerListener listener(JobQueue queue, AutomationHook delegate) {
        return new AgentTriggerListener(queue, delegate);
    }

    /** Decorates the realtime bus hook so record updates also reach objective triggers. */
    public static BusNotificationHook busHook(JobQueue queue, BusNotificationHook delegate) {
        if (queue == null || delegate == null)
            throw new IllegalArgumentException("queue and bus hook are required");
        return new BusNotificationHook() {
            @Override public String busModel() { return delegate.busModel(); }
            @Override
            public List<Integer> onWrite(CallContext ctx, String model, List<Integer> ids,
                                         Set<String> fields) throws Exception {
                List<Integer> created = delegate.onWrite(ctx, model, ids, fields);
                if (ctx instanceof Env env)
                    onEvent(env, queue, "bus.notification", model, ids, fields,
                            System.currentTimeMillis());
                return created;
            }
            @Override
            public List<Integer> onChatterMessage(CallContext ctx, String model, int id,
                                                  Map<String, Object> message) throws Exception {
                return delegate.onChatterMessage(ctx, model, id, message);
            }
        };
    }

    public static final class AgentTriggerListener implements AutomationHook {
        private final JobQueue queue;
        private final AutomationHook delegate;

        private AgentTriggerListener(JobQueue queue, AutomationHook delegate) {
            if (queue == null) throw new IllegalArgumentException("JobQueue is required");
            this.queue = queue;
            this.delegate = delegate;
        }

        @Override
        public void run(CallContext ctx, String trigger, String model,
                        Collection<Integer> ids, Set<String> fields) throws Exception {
            if (delegate != null) delegate.run(ctx, trigger, model, ids, fields);
            if (!(ctx instanceof Env env) || trigger == null
                    || !Set.of("on_create", "on_write", "on_unlink").contains(trigger)) return;
            onEvent(env, queue, "orm." + trigger, model, ids, fields,
                    System.currentTimeMillis());
        }
    }

    private static AgentSessionService.Session createSession(Env business,
                                                             Map<String, Object> objective,
                                                             Map<String, Object> payload,
                                                             AgentSessionService sessions,
                                                             String envelopeId, long now)
            throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("objective_id", objective.get("id"));
        attrs.put("role", objective.get("agent"));
        attrs.put("envelope_id", envelopeId);
        if (objective.get("on_behalf_of_uid") instanceof Number n)
            attrs.put("on_behalf_of_uid", n.intValue());
        for (String key : List.of("max_tool_calls", "max_provider_calls",
                "max_context_chars", "max_wall_millis"))
            if (objective.get(key) instanceof Number n) attrs.put(key, n.intValue());
        String prompt = bounded(String.valueOf(objective.get("objective")))
                + " Event: " + payload.get("event") + " " + payload.get("model")
                + " ids=" + payload.get("ids");
        return sessions.create(business, prompt,
                Math.max(1, Math.min(num(objective.get("max_iterations")), 64)),
                Math.max(1, Math.min(num(objective.get("max_wall_millis")), 120_000L)),
                "objective-driver", now, attrs);
    }

    private static AgentSessionService.Session findSession(Env sys, int objectiveId,
                                                           String envelopeId) {
        if (sys.reg.model(AgentDefs.SESSION) == null) return null;
        List<Integer> ids = sys.search(AgentDefs.SESSION, List.of(
                List.of("objective_id", "=", objectiveId),
                List.of("envelope_id", "=", envelopeId)));
        if (ids.isEmpty()) return null;
        AgentSessionService service = new AgentSessionService((e, s) -> null);
        return service.get(sys, ids.get(0));
    }

    private static void markDone(Env sys, int sessionId) throws Exception {
        Map<String, Object> row = sys.store.get(AgentDefs.SESSION, sessionId);
        if (row == null || "done".equals(row.get("state"))) return;
        if (Set.of("error", "timeout", "max_iterations", "rejected").contains(row.get("state")))
            return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "done");
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
    }

    private static Map<String, Object> outcome(String status, int sessionId,
                                               boolean completed, Object evidence) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("session_id", sessionId);
        out.put("completed", completed);
        out.put("evidence", evidence == null ? List.of() : evidence);
        return out;
    }

    private static boolean matches(Map<String, Object> objective, String event, String model,
                                   Set<String> fields, long generation) {
        if (num(objective.get("generation")) != generation) return false;
        if (!event.equals(objective.get("trigger_event"))) return false;
        if (!model.equals(objective.get("trigger_model"))) return false;
        Object watch = objective.get("trigger_fields");
        if (watch == null || String.valueOf(watch).isBlank()) return true;
        if (fields == null) return false;
        for (String part : String.valueOf(watch).split(",")) {
            String field = part.trim();
            if (!field.isEmpty() && fields.contains(field)) return true;
        }
        return false;
    }

    private static List<Integer> boundedIds(Collection<Integer> ids) {
        List<Integer> out = new ArrayList<>();
        if (ids != null)
            for (Integer id : ids) {
                if (id == null || id <= 0) continue;
                out.add(id);
                if (out.size() >= MAX_IDS) break;
            }
        return List.copyOf(out);
    }

    private static List<String> boundedFields(Set<String> fields) {
        List<String> out = new ArrayList<>();
        if (fields != null)
            for (String field : fields) {
                if (field == null || field.isBlank() || field.length() > 128) continue;
                out.add(field);
                if (out.size() >= MAX_FIELDS) break;
            }
        out.sort(String::compareTo);
        return List.copyOf(out);
    }

    private static String bounded(String value) {
        String safe = value == null ? "" : value;
        return safe.length() <= MAX_STATE_CHARS ? safe
                : safe.substring(0, MAX_STATE_CHARS) + "...[truncated]";
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) { return o instanceof Number n ? n.intValue() : 0; }
}
