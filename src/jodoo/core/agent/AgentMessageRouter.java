package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * R47 message-only external ingress: normalizes an untrusted {@link MessageEnvelope}
 * into deterministic routing to a declared internal agent role. The role's dedicated
 * {@code res.users} principal runs on the intersection of agent and delegating human
 * ACLs, with a role-restricted tool subset, a durable R46 session and an audited
 * {@code ai.agent.run}. Outside callers never see tools, transcript internals or uids.
 */
public final class AgentMessageRouter implements MessageService.InboundRouter {
    private static final int MAX_SUMMARY = 256;
    private static final int MAX_PROMPT = 4_096;
    private static final Set<String> CRITERIA = Set.of("message_kind", "domain", "model", "xmlid");

    private final Function<AiAgentSpec, AgentSessionService> serviceFactory;
    private final ServerConfig config;

    public AgentMessageRouter(ServerConfig config) {
        this(spec -> AgentService.sessionService(config)
                .withAllowedTools(Set.copyOf(spec.allowedTools())), config);
    }

    /** Convenience constructor for a single provider resolver shared by all roles. */
    public AgentMessageRouter(AgentSessionService.ProviderResolver resolver) {
        this(spec -> new AgentSessionService(resolver).withAllowedTools(Set.copyOf(spec.allowedTools())),
                defaultConfig());
    }

    /** Explicit per-role session service factory (used for role-scoped approval policies). */
    public AgentMessageRouter(Function<AiAgentSpec, AgentSessionService> serviceFactory) {
        this(serviceFactory, defaultConfig());
    }

    private AgentMessageRouter(Function<AiAgentSpec, AgentSessionService> serviceFactory,
                               ServerConfig config) {
        if (serviceFactory == null) throw new IllegalArgumentException("service factory is required");
        if (config == null) throw new IllegalArgumentException("config is required");
        this.serviceFactory = serviceFactory;
        this.config = config;
    }

    @Override
    public void route(Env env, MessageEnvelope envelope) throws Exception {
        Neutralization.assertInboundAllowed(env, "agent.message.routing");
        if (env == null || envelope == null || !envelope.isInbound())
            throw new IllegalArgumentException("inbound envelope is required");
        AgentRoleService.withdrawUninstalled(env);
        String envelopeId = envelope.idempotencyKey();
        if (alreadyRouted(env, envelopeId)) return;
        Map<String, String> criteria = criteria(envelope);
        List<AiAgentSpec> matches = new ArrayList<>();
        for (AiAgentSpec spec : AgentRoleService.roles(env)) {
            if (spec.matches(criteria.get("message_kind"), criteria.get("domain"),
                    criteria.get("model"), criteria.get("xmlid"))) matches.add(spec);
        }
        if (matches.isEmpty()) {
            deadLetter(env, envelope, "unroutable");
            return;
        }
        if (matches.size() > 1) {
            deadLetter(env, envelope, "ambiguous");
            return;
        }
        AiAgentSpec spec = matches.get(0);
        int agentUid = AgentRoleService.provision(env, spec);
        if (agentUid <= 0) {
            deadLetter(env, envelope, "agent_user_unavailable");
            return;
        }
        int onBehalfOfUid = env.uid != Env.SUPERUSER_ID ? env.uid : 0;
        AccessControl effective = AgentRoleService.intersect(
                AgentRoleService.agentAcl(env), env.acl);
        Env business = new Env(env.reg, env.store, agentUid, effective);
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("role", spec.name());
        attrs.put("agent", spec.name());
        attrs.put("envelope_id", envelopeId);
        attrs.put("on_behalf_of_uid", onBehalfOfUid);
        if (envelope.correlationId() != null) attrs.put("correlation_id", envelope.correlationId());
        String prompt = envelope.body() == null ? "" : envelope.body();
        if (prompt.length() > MAX_PROMPT) prompt = prompt.substring(0, MAX_PROMPT);
        AgentSessionService sessions = serviceFactory.apply(spec);
        AgentSessionService.Session session = sessions.create(business, prompt,
                config.aiMaxIterations(), config.aiTimeoutMillis(),
                "agent-router", System.currentTimeMillis(), attrs);
        AgentSessionService.StepResult step = sessions.advance(business, session.id(),
                "agent-router", System.currentTimeMillis(), 30_000L);
        if ("error".equals(step.state()) && "human".equals(spec.handoffPolicy())) {
            sessions.pauseForHuman(business, session.id(), "paused for human handoff");
        }
    }

    /** Message-level acknowledgement for the outside sender; never exposes tools or transcript. */
    public static Map<String, Object> ack(Env env, int runId) {
        Env sys = new Env(env.reg, env.store);
        Map<String, Object> run = sys.store.get(AgentDefs.RUN, runId);
        if (run == null) throw new IllegalArgumentException("unknown agent run #" + runId);
        String state = String.valueOf(run.get("state"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "awaiting_human".equals(state) || "paused".equals(state)
                ? "awaiting_human" : "accepted");
        out.put("agent", run.get("agent"));
        out.put("envelope_id", run.get("envelope_id"));
        String summary = "awaiting_human".equals(out.get("status"))
                ? "awaiting human handoff"
                : String.valueOf(run.get("output") == null ? "" : run.get("output"));
        out.put("summary", summary.length() <= MAX_SUMMARY ? summary
                : summary.substring(0, MAX_SUMMARY) + "...[truncated]");
        return out;
    }

    /** Bounded dead-letter queue for unroutable, ambiguous or failed ingress. */
    public static List<Map<String, Object>> deadLetters(Env env) {
        Env sys = new Env(env.reg, env.store);
        List<Integer> ids = sys.search(AgentDefs.DEAD_LETTER, List.of());
        List<Map<String, Object>> rows = sys.read(AgentDefs.DEAD_LETTER, ids, List.of());
        rows.sort(Comparator.comparingInt(r -> ((Number) r.get("id")).intValue()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> safe = new LinkedHashMap<>();
            for (String key : List.of("envelope_id", "channel", "sender", "reason", "generation"))
                safe.put(key, row.get(key));
            out.add(safe);
        }
        return List.copyOf(out);
    }

    private static boolean alreadyRouted(Env env, String envelopeId) {
        if (envelopeId == null || envelopeId.isBlank()) return false;
        Env sys = new Env(env.reg, env.store);
        for (String model : List.of(AgentDefs.RUN, AgentDefs.SESSION)) {
            if (sys.reg.model(model) == null) continue;
            List<Integer> ids = sys.search(model,
                    List.of(List.of("envelope_id", "=", envelopeId)));
            if (!ids.isEmpty()) return true;
        }
        return false;
    }

    private static void deadLetter(Env env, MessageEnvelope envelope, String reason)
            throws Exception {
        Env sys = new Env(env.reg, env.store);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("envelope_id", envelope.idempotencyKey());
        vals.put("channel", envelope.channel());
        vals.put("sender", envelope.sender() == null ? "unknown" : envelope.sender());
        vals.put("reason", reason);
        vals.put("body", envelope.body() == null ? "" : envelope.body());
        vals.put("generation", env.reg.generation);
        sys.create(AgentDefs.DEAD_LETTER, vals);
    }

    /** Only explicitly allowlisted routing keys are read; uid / tool claims are never trusted. */
    private static Map<String, String> criteria(MessageEnvelope envelope) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : CRITERIA) {
            Object raw = envelope.metadata() == null ? null : envelope.metadata().get(key);
            if (raw != null) {
                String value = String.valueOf(raw).trim();
                if (value.length() <= 128) out.put(key, value);
            }
        }
        if (!out.containsKey("message_kind") && envelope.subject() != null
                && !envelope.subject().isBlank() && envelope.subject().length() <= 128)
            out.put("message_kind", envelope.subject().trim());
        return out;
    }

    private static ServerConfig defaultConfig() {
        return ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/disabled").aiModel("internal").build();
    }
}
