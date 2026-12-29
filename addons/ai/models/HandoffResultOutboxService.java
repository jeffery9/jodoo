package jodoo.addons.ai.models;

import jodoo.core.agent.AgentRoleService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.worker.WorkerDefs;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Transactional result-delivery outbox for Agent Handoff Pages per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-GEN-003). Completion records an
 * idempotent outbox event keyed by {@code page:<id>:result} in the same
 * transaction as the immutable page result; revocation and expiry record a
 * non-completed termination event through the same outbox. The system consumer
 * re-checks the owning execution gates (checkpoint pause state, role tool
 * allowlist, generation pinning, objective generation and neutralization),
 * appends the result to the owning session transcript, drives the explicit
 * checkpoint mapping, retries with bounded exponential backoff, records failure
 * and dead-letter events without reporting success, and never duplicates the
 * transcript entry.
 */
public final class HandoffResultOutboxService {
    public static final int DEFAULT_MAX_ATTEMPTS = 5;
    public static final long BASE_BACKOFF_SECONDS = 1L;
    public static final long MAX_BACKOFF_SECONDS = 60L;
    public static final String CRON_METHOD = "action_process_due";
    public static final String CRON_NAME = "Agent Handoff Page result outbox delivery";
    private static final int CRON_INTERVAL_MINUTES = 1;

    private static final Set<String> TERMINAL_SESSION_STATES = Set.of(
            "done", "error", "timeout", "max_iterations", "rejected");
    private static final List<String> OUTBOX_FIELDS = List.of(
            "event_key", "page_id", "page_version", "kind", "state", "payload_json",
            "owning_session_id", "owning_run_id", "owning_objective_id", "generation",
            "attempts", "max_attempts", "next_attempt_at", "last_error", "created_at",
            "updated_at", "delivered_at");

    private record Validated(int sessionId, Map<String, Object> session) {}

    private HandoffResultOutboxService() {}

    /** Atomically records the idempotent result-delivery event keyed by {@code page:<id>:result}. */
    static int enqueueResult(Env env, Map<String, Object> pageRow, Map<String, Object> resultPayload,
                             String decision, Instant now) throws Exception {
        if (env == null || pageRow == null) return 0;
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.OUTBOX) == null) return 0;
        int pageId = HandoffPageService.intOf(pageRow.get("id"));
        if (pageId <= 0) return 0;
        Instant ts = now == null ? Instant.now() : now;
        String key = eventKey(pageId, "result");
        int existing = findByKey(root, key);
        if (existing > 0) return existing;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "result");
        payload.put("page_id", pageId);
        payload.put("page_version", HandoffPageService.intOf(pageRow.get("version")));
        payload.put("checkpoint_kind", pageRow.get("checkpoint_kind"));
        payload.put("operator_user_id", HandoffPageService.intOf(pageRow.get("operator_user_id")));
        payload.put("operator_identity_id",
                HandoffPageService.intOf(pageRow.get("operator_identity_id")));
        payload.put("completed_at", ts.toString());
        payload.put("decision", decision);
        payload.put("result", resultPayload);
        Map<String, Object> vals = baseVals(root, pageRow, key, "result", payload, ts);
        return root.create(AiHandoffDefs.OUTBOX, vals);
    }

    /**
     * Records a non-completed termination event (revocation, expiry or cancellation) through the
     * same outbox when the page is attached to an owning execution.
     */
    static int enqueueTermination(Env env, Map<String, Object> pageRow, String state, String reason,
                                  Instant now) throws Exception {
        if (env == null || pageRow == null) return 0;
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.OUTBOX) == null) return 0;
        int pageId = HandoffPageService.intOf(pageRow.get("id"));
        if (pageId <= 0) return 0;
        int owningSession = HandoffPageService.intOf(pageRow.get("owning_session_id"));
        int owningRun = HandoffPageService.intOf(pageRow.get("owning_run_id"));
        int owningObjective = HandoffPageService.intOf(pageRow.get("owning_objective_id"));
        if (owningSession <= 0 && owningRun <= 0 && owningObjective <= 0) return 0;
        Instant ts = now == null ? Instant.now() : now;
        String key = eventKey(pageId, "termination");
        int existing = findByKey(root, key);
        if (existing > 0) return existing;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", "termination");
        payload.put("page_id", pageId);
        payload.put("page_version", HandoffPageService.intOf(pageRow.get("version")));
        payload.put("state", state);
        payload.put("reason", reason);
        payload.put("terminated_at", ts.toString());
        payload.put("operator_user_id", HandoffPageService.intOf(pageRow.get("operator_user_id")));
        payload.put("operator_identity_id",
                HandoffPageService.intOf(pageRow.get("operator_identity_id")));
        payload.put("outcome", "terminated");
        Map<String, Object> vals = baseVals(root, pageRow, key, "termination", payload, ts);
        return root.create(AiHandoffDefs.OUTBOX, vals);
    }

    /** Pauses the owning agent execution at the handoff checkpoint after a bound delivery. */
    static void pauseOwningExecution(Env env, Map<String, Object> pageRow, int pageId, Instant now)
            throws Exception {
        if (env == null || pageRow == null) return;
        Env root = env.sudo();
        if (root.reg.model(AgentDefs.SESSION) == null) return;
        int sessionId = HandoffPageService.intOf(pageRow.get("owning_session_id"));
        if (sessionId <= 0) sessionId = sessionForRun(root, HandoffPageService.intOf(pageRow.get("owning_run_id")));
        if (sessionId <= 0 || !root.recordExists(AgentDefs.SESSION, sessionId)) return;
        Map<String, Object> session = root.store.get(AgentDefs.SESSION, sessionId);
        if (session == null) return;
        String state = HandoffPageService.str(session.get("state"));
        if (state != null && TERMINAL_SESSION_STATES.contains(state)) return;
        if (numLong(session.get("generation")) != root.reg.generation) return;
        if ("awaiting_human".equals(state)) return;
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "awaiting_human");
        upd.put("error", "awaiting handoff page #" + pageId);
        upd.put("lease_owner", null);
        upd.put("lease_until", 0);
        root.write(AgentDefs.SESSION, List.of(sessionId), upd);
        int runId = HandoffPageService.intOf(session.get("run_id"));
        if (runId > 0 && root.reg.model(AgentDefs.RUN) != null
                && root.recordExists(AgentDefs.RUN, runId)) {
            Map<String, Object> runUpd = new LinkedHashMap<>();
            runUpd.put("state", "awaiting_human");
            runUpd.put("error", "awaiting handoff page #" + pageId);
            root.write(AgentDefs.RUN, List.of(runId), runUpd);
        }
    }

    /**
     * Ensures one active {@code ir.cron} row invokes {@link #CRON_METHOD} when the worker
     * models are present, so the host cron pool processes due outbox events automatically.
     * Returns the cron id, or 0 when the worker subsystem or outbox model is unavailable.
     */
    public static int ensureCron(Env env, Instant now) throws Exception {
        if (env == null) return 0;
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.OUTBOX) == null
                || root.reg.model(WorkerDefs.IR_CRON) == null) return 0;
        List<Integer> existing = root.search(WorkerDefs.IR_CRON,
                List.of(List.of("model", "=", AiHandoffDefs.OUTBOX),
                        List.of("method", "=", CRON_METHOD)));
        if (!existing.isEmpty()) return existing.get(0);
        Instant ts = now == null ? Instant.now() : now;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", CRON_NAME);
        vals.put("model", AiHandoffDefs.OUTBOX);
        vals.put("method", CRON_METHOD);
        vals.put("args", "[]");
        vals.put("interval_type", "minutes");
        vals.put("interval_number", CRON_INTERVAL_MINUTES);
        vals.put("numbercall", -1);
        vals.put("doall", false);
        vals.put("nextcall", ts.toString());
        vals.put("active", true);
        vals.put("state", "function");
        vals.put("uid", Env.SUPERUSER_ID);
        return root.create(WorkerDefs.IR_CRON, vals);
    }

    /** Removes the handoff outbox cron rows before the addon's models are withdrawn. */
    public static int removeCron(Env env) throws Exception {
        if (env == null) return 0;
        Env root = env.sudo();
        if (root.reg.model(WorkerDefs.IR_CRON) == null) return 0;
        List<Integer> ids = root.search(WorkerDefs.IR_CRON,
                List.of(List.of("model", "=", AiHandoffDefs.OUTBOX),
                        List.of("method", "=", CRON_METHOD)));
        if (ids.isEmpty()) return 0;
        root.unlink(WorkerDefs.IR_CRON, ids);
        return ids.size();
    }

    /**
     * Processes every pending outbox event whose backoff deadline has passed. Requires a system
     * environment; business callers never deliver results to the owning execution directly.
     */
    public static Map<String, Object> processDue(Env env, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        requireSystem(env);
        Instant ts = now == null ? Instant.now() : now;
        Env root = env.sudo();
        Map<String, Object> summary = new LinkedHashMap<>();
        List<Map<String, Object>> results = new ArrayList<>();
        int processed = 0, delivered = 0, failed = 0, deadLettered = 0;
        if (root.reg.model(AiHandoffDefs.OUTBOX) != null) {
            List<Integer> ids = root.search(AiHandoffDefs.OUTBOX,
                    List.of(List.of("state", "=", "pending")));
            ids.sort(Integer::compareTo);
            for (int id : ids) {
                Map<String, Object> row = loadOutbox(root, id);
                if (row == null || !"pending".equals(HandoffPageService.str(row.get("state")))) continue;
                if (!isDue(row, ts)) continue;
                processed++;
                Map<String, Object> result = attempt(root, id, ts);
                results.add(result);
                String state = HandoffPageService.str(result.get("state"));
                if ("delivered".equals(state)) delivered++;
                else if ("dead_letter".equals(state)) deadLettered++;
                else failed++;
            }
        }
        summary.put("processed", processed);
        summary.put("delivered", delivered);
        summary.put("failed", failed);
        summary.put("dead_letter", deadLettered);
        summary.put("results", results);
        return summary;
    }

    /**
     * Explicit operator or administrative re-delivery of one outbox event: resets the retry
     * budget and attempts delivery once.
     */
    public static Map<String, Object> redeliver(Env env, int outboxId, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        requireSystem(env);
        Instant ts = now == null ? Instant.now() : now;
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.OUTBOX) == null)
            throw new IllegalArgumentException("result outbox is unavailable");
        Map<String, Object> row = loadOutbox(root, outboxId);
        if (row == null) throw new IllegalArgumentException("result outbox event is not available");
        if ("delivered".equals(HandoffPageService.str(row.get("state"))))
            return outcome(row, false);
        Map<String, Object> reset = new LinkedHashMap<>();
        reset.put("state", "pending");
        reset.put("attempts", 0);
        reset.put("next_attempt_at", ts.toString());
        reset.put("last_error", null);
        reset.put("updated_at", ts.toString());
        root.write(AiHandoffDefs.OUTBOX, List.of(outboxId), reset);
        return attempt(root, outboxId, ts);
    }

    private static Map<String, Object> attempt(Env root, int outboxId, Instant now) throws Exception {
        Map<String, Object> row = loadOutbox(root, outboxId);
        if (row == null) throw new IllegalArgumentException("result outbox event is not available");
        String state = HandoffPageService.str(row.get("state"));
        if ("delivered".equals(state) || "dead_letter".equals(state))
            return outcome(row, false);
        try {
            return root.inTransaction(() -> deliverOnce(root, row, now));
        } catch (Exception e) {
            recordFailure(root, outboxId, e, now);
            Map<String, Object> after = loadOutbox(root, outboxId);
            return outcome(after, true);
        }
    }

    private static Map<String, Object> deliverOnce(Env root, Map<String, Object> row, Instant now)
            throws Exception {
        int outboxId = HandoffPageService.intOf(row.get("id"));
        int pageId = HandoffPageService.intOf(row.get("page_id"));
        int version = HandoffPageService.intOf(row.get("page_version"));
        String kind = HandoffPageService.str(row.get("kind"));
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        Map<String, Object> payload;
        try {
            payload = Json.object(HandoffPageService.str(row.get("payload_json")));
        } catch (RuntimeException e) {
            throw new IllegalStateException("result outbox payload is invalid");
        }
        Validated validated = validateOwningExecution(root, page, row, payload);
        int sessionId = validated.sessionId();
        Map<String, Object> session = validated.session();

        String checkpoint = HandoffPageService.str(page.get("checkpoint_kind"));
        String decision = "result".equals(kind)
                ? HandoffPageService.blankToNull(HandoffPageService.str(payload.get("decision")))
                : null;
        if ("result".equals(kind) && "approval".equals(checkpoint)
                && ("approve".equals(decision) || "revise".equals(decision))
                && pendingToolCall(session) == null)
            throw new IllegalStateException("no pending tool call for " + decision);
        String reviseContent = "result".equals(kind) && "revise".equals(decision)
                ? reviseContent(payload) : null;

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("type", "result".equals(kind) ? "handoff_result" : "handoff_termination");
        message.put("event_key", row.get("event_key"));
        message.put("page_id", pageId);
        message.put("page_version", version);
        message.put("owning_session_id", sessionId);
        message.put("operator_user_id", HandoffPageService.intOf(payload.get("operator_user_id")));
        message.put("operator_identity_id",
                HandoffPageService.intOf(payload.get("operator_identity_id")));
        if ("result".equals(kind)) {
            message.put("checkpoint_kind", checkpoint);
            message.put("decision", decision);
            message.put("completed_at", payload.get("completed_at"));
            message.put("result", payload.get("result"));
        } else {
            message.put("state", payload.get("state"));
            message.put("reason", payload.get("reason"));
            message.put("terminated_at", payload.get("terminated_at"));
            message.put("outcome", "terminated");
        }
        AgentSessionService sessions = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        sessions.appendHumanMessage(root, sessionId, Json.stringify(message));
        if ("result".equals(kind)) {
            if ("approval".equals(checkpoint)) {
                sessions.handoffInTransaction(root, sessionId, decision, reviseContent);
            } else if ("confirmation".equals(checkpoint)) {
                if ("confirm".equals(decision))
                    sessions.resumeFromHandoff(root, sessionId, "handoff page confirmed");
            } else {
                sessions.resumeFromHandoff(root, sessionId, "handoff page result delivered");
            }
        }

        int attempts = HandoffPageService.intOf(row.get("attempts")) + 1;
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "delivered");
        upd.put("attempts", attempts);
        upd.put("delivered_at", now.toString());
        upd.put("updated_at", now.toString());
        upd.put("next_attempt_at", null);
        upd.put("last_error", null);
        root.write(AiHandoffDefs.OUTBOX, List.of(outboxId), upd);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("event_key", row.get("event_key"));
        extra.put("outbox_id", outboxId);
        extra.put("owning_session_id", sessionId);
        if ("result".equals(kind)) {
            if (decision != null) extra.put("decision", decision);
        } else {
            extra.put("termination_state", payload.get("state"));
            extra.put("outcome", "terminated");
        }
        HandoffPageService.appendAudit(root, pageId, version, kind + ".delivered", "success",
                root.uid, HandoffPageService.intOf(page.get("operator_user_id")), null, null, null,
                extra, now);
        Map<String, Object> after = loadOutbox(root, outboxId);
        return outcome(after, true);
    }

    private static Validated validateOwningExecution(Env root, Map<String, Object> page,
                                                     Map<String, Object> row,
                                                     Map<String, Object> payload) throws Exception {
        Neutralization.assertEgressAllowed(root, "ai.provider");
        int sessionId = resolveOwningSession(root, page, row);
        if (sessionId <= 0)
            throw new IllegalStateException("owning agent execution is missing");
        if (root.reg.model(AgentDefs.SESSION) == null
                || !root.recordExists(AgentDefs.SESSION, sessionId))
            throw new IllegalStateException("owning agent execution is missing");
        Map<String, Object> session = root.store.get(AgentDefs.SESSION, sessionId);
        if (session == null) throw new IllegalStateException("owning agent execution is missing");
        String state = HandoffPageService.str(session.get("state"));
        if (state != null && TERMINAL_SESSION_STATES.contains(state))
            throw new IllegalStateException("owning agent execution is terminated: " + state);
        if (!"awaiting_human".equals(state) && !"paused".equals(state))
            throw new IllegalStateException(
                    "owning agent execution is not paused at the handoff checkpoint");
        if (numLong(session.get("generation")) != root.reg.generation)
            throw new IllegalStateException("owning agent execution generation mismatch");
        int objectiveId = HandoffPageService.intOf(page.get("owning_objective_id"));
        if (objectiveId > 0) {
            if (root.reg.model(AgentDefs.OBJECTIVE) == null
                    || !root.recordExists(AgentDefs.OBJECTIVE, objectiveId))
                throw new IllegalStateException("owning agent objective is missing");
            Map<String, Object> objective = root.store.get(AgentDefs.OBJECTIVE, objectiveId);
            if (objective == null)
                throw new IllegalStateException("owning agent objective is missing");
            if (!Boolean.TRUE.equals(objective.get("active")))
                throw new IllegalStateException("owning agent objective is unavailable");
            if (numLong(objective.get("generation")) != root.reg.generation)
                throw new IllegalStateException("owning agent objective generation mismatch");
        }
        String role = HandoffPageService.blankToNull(HandoffPageService.str(session.get("role")));
        if (role != null) {
            AiAgentSpec spec = AgentRoleService.role(root, role);
            if (spec == null)
                throw new IllegalStateException("agent role unavailable: " + role);
            Map<String, Object> pending = pendingToolCall(session);
            if (pending != null) {
                String name = HandoffPageService.str(pending.get("name"));
                if (name != null && !name.isBlank() && !spec.allowedTools().contains(name))
                    throw new IllegalStateException("pending tool is not allowed by the agent role");
            }
        }
        return new Validated(sessionId, session);
    }

    private static void recordFailure(Env root, int outboxId, Throwable failure, Instant now)
            throws Exception {
        String reason = safeReason(failure);
        root.inTransaction(() -> {
            Map<String, Object> fresh = loadOutbox(root, outboxId);
            if (fresh == null) return null;
            int attempts = HandoffPageService.intOf(fresh.get("attempts")) + 1;
            int max = HandoffPageService.intOf(fresh.get("max_attempts"));
            if (max <= 0) max = DEFAULT_MAX_ATTEMPTS;
            boolean dead = attempts >= max;
            Instant next = dead ? null : now.plusSeconds(backoffSeconds(attempts));
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("state", dead ? "dead_letter" : "pending");
            upd.put("attempts", attempts);
            upd.put("last_error", reason);
            upd.put("updated_at", now.toString());
            upd.put("next_attempt_at", next == null ? null : next.toString());
            root.write(AiHandoffDefs.OUTBOX, List.of(outboxId), upd);
            String kind = HandoffPageService.str(fresh.get("kind"));
            if (kind == null || kind.isBlank()) kind = "result";
            int pageId = HandoffPageService.intOf(fresh.get("page_id"));
            int version = HandoffPageService.intOf(fresh.get("page_version"));
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("event_key", fresh.get("event_key"));
            extra.put("outbox_id", outboxId);
            extra.put("attempts", attempts);
            extra.put("max_attempts", max);
            extra.put("owning_session_id",
                    HandoffPageService.intOf(fresh.get("owning_session_id")));
            if (next != null) extra.put("next_attempt_at", next.toString());
            int operatorUid = 0;
            try {
                operatorUid = HandoffPageService.intOf(
                        HandoffPageService.loadPage(root, pageId).get("operator_user_id"));
            } catch (RuntimeException ignored) {
                // Failure audit still records the outbox event when the page is unavailable.
            }
            HandoffPageService.appendAudit(root, pageId, version, kind + ".delivery.failed",
                    "failed", root.uid, operatorUid, null, null, reason, extra, now);
            if (dead)
                HandoffPageService.appendAudit(root, pageId, version,
                        kind + ".delivery.dead_letter", "failed", root.uid, operatorUid, null,
                        null, reason, extra, now);
            return null;
        });
    }

    private static int resolveOwningSession(Env root, Map<String, Object> page,
                                            Map<String, Object> row) {
        int sessionId = HandoffPageService.intOf(row.get("owning_session_id"));
        if (sessionId <= 0) sessionId = HandoffPageService.intOf(page.get("owning_session_id"));
        if (sessionId <= 0) {
            int runId = HandoffPageService.intOf(row.get("owning_run_id"));
            if (runId <= 0) runId = HandoffPageService.intOf(page.get("owning_run_id"));
            sessionId = sessionForRun(root, runId);
        }
        if (sessionId <= 0) {
            int objectiveId = HandoffPageService.intOf(row.get("owning_objective_id"));
            if (objectiveId <= 0) objectiveId = HandoffPageService.intOf(page.get("owning_objective_id"));
            if (objectiveId > 0 && root.reg.model(AgentDefs.SESSION) != null) {
                List<Integer> ids = root.search(AgentDefs.SESSION,
                        List.of(List.of("objective_id", "=", objectiveId)));
                if (!ids.isEmpty()) {
                    ids.sort(Integer::compareTo);
                    sessionId = ids.get(ids.size() - 1);
                }
            }
        }
        return sessionId;
    }

    private static int sessionForRun(Env root, int runId) {
        if (runId <= 0 || root.reg.model(AgentDefs.RUN) == null
                || !root.recordExists(AgentDefs.RUN, runId)) return 0;
        Map<String, Object> run = root.store.get(AgentDefs.RUN, runId);
        return run == null ? 0 : HandoffPageService.intOf(run.get("session_id"));
    }

    private static Map<String, Object> pendingToolCall(Map<String, Object> session) {
        if (session == null) return null;
        Object raw = session.get("pending_tool_call");
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Json.object(s);
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static String reviseContent(Map<String, Object> payload) {
        Object result = payload.get("result");
        if (!(result instanceof Map<?, ?> m))
            throw new IllegalArgumentException("revise requires replacement content");
        Object content = m.get("content");
        if (content == null) content = m.get("values");
        if (content == null) throw new IllegalArgumentException("revise requires replacement content");
        if (content instanceof String s) {
            try {
                Json.object(s);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("revise requires replacement content");
            }
            return s;
        }
        return Json.stringify(content);
    }

    private static Map<String, Object> baseVals(Env root, Map<String, Object> pageRow, String key,
                                                String kind, Map<String, Object> payload,
                                                Instant ts) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("event_key", key);
        vals.put("page_id", HandoffPageService.intOf(pageRow.get("id")));
        vals.put("page_version", HandoffPageService.intOf(pageRow.get("version")));
        vals.put("kind", kind);
        vals.put("state", "pending");
        vals.put("payload_json", Json.stringify(payload));
        vals.put("owning_session_id", HandoffPageService.intOf(pageRow.get("owning_session_id")));
        vals.put("owning_run_id", HandoffPageService.intOf(pageRow.get("owning_run_id")));
        vals.put("owning_objective_id",
                HandoffPageService.intOf(pageRow.get("owning_objective_id")));
        vals.put("generation", HandoffPageService.intOf(pageRow.get("generation")));
        vals.put("attempts", 0);
        vals.put("max_attempts", DEFAULT_MAX_ATTEMPTS);
        vals.put("next_attempt_at", ts.toString());
        vals.put("last_error", null);
        vals.put("created_at", ts.toString());
        vals.put("updated_at", ts.toString());
        vals.put("delivered_at", null);
        return vals;
    }

    private static int findByKey(Env root, String key) {
        List<Integer> ids = root.search(AiHandoffDefs.OUTBOX,
                List.of(List.of("event_key", "=", key)));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    private static Map<String, Object> loadOutbox(Env root, int id) {
        if (id <= 0 || root.reg.model(AiHandoffDefs.OUTBOX) == null
                || !root.recordExists(AiHandoffDefs.OUTBOX, id)) return null;
        List<Map<String, Object>> rows = root.read(AiHandoffDefs.OUTBOX, List.of(id), OUTBOX_FIELDS);
        if (rows.isEmpty()) return null;
        Map<String, Object> out = new LinkedHashMap<>(rows.get(0));
        out.put("id", id);
        return out;
    }

    private static boolean isDue(Map<String, Object> row, Instant now) {
        String next = HandoffPageService.str(row.get("next_attempt_at"));
        if (next == null || next.isBlank()) return true;
        try {
            return !Instant.parse(next).isAfter(now);
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static Map<String, Object> outcome(Map<String, Object> row, boolean attempted) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("outbox_id", row == null ? 0 : HandoffPageService.intOf(row.get("id")));
        out.put("event_key", row == null ? null : row.get("event_key"));
        out.put("page_id", row == null ? 0 : HandoffPageService.intOf(row.get("page_id")));
        out.put("kind", row == null ? null : row.get("kind"));
        out.put("state", row == null ? null : row.get("state"));
        out.put("attempts", row == null ? 0 : HandoffPageService.intOf(row.get("attempts")));
        out.put("next_attempt_at", row == null ? null : row.get("next_attempt_at"));
        out.put("last_error", row == null ? null : row.get("last_error"));
        out.put("attempted", attempted);
        return out;
    }

    private static void requireSystem(Env env) {
        if (env.uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException(
                    "result outbox processing requires a system environment");
    }

    private static long backoffSeconds(int attempts) {
        int exponent = Math.max(0, Math.min(attempts - 1, 20));
        long delay = BASE_BACKOFF_SECONDS * (1L << exponent);
        return Math.min(MAX_BACKOFF_SECONDS, delay);
    }

    private static String safeReason(Throwable failure) {
        String raw = failure == null ? "delivery failed"
                : (failure.getMessage() == null || failure.getMessage().isBlank()
                ? failure.getClass().getSimpleName() : failure.getMessage());
        String redacted = raw.replaceAll(
                "(?i)(api[_-]?key|authorization|bearer|token|secret)\\s*[:=]?\\s*\\S+", "$1 [redacted]");
        return redacted.length() > 512 ? redacted.substring(0, 512) : redacted;
    }

    private static String eventKey(int pageId, String kind) {
        return "page:" + pageId + ":" + kind;
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    private static long numLong(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        return 0L;
    }
}
