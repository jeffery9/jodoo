package jodoo.core.agent;

import jodoo.core.ir.AclService;
import jodoo.core.res.ResDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R47 first-class internal agent user identity and ACL intersection. Each declared
 * role maps to a dedicated non-interactive {@code res.users} principal with no password
 * or web session; effective rights on delegated business calls are the intersection of
 * the agent principal's ACL and the delegating human's ACL (invariant 22).
 */
public final class AgentRoleService {
    private static final String LOGIN_PREFIX = "agent.";
    private static final String AGENT_MODEL = "ai.agent";
    private static final List<String> AGENT_FIELDS = List.of("name", "description",
            "message_kind", "domain", "model", "xmlid", "allowed_tools", "provider_name",
            "handoff_policy");

    private AgentRoleService() {}

    /** Registry roles plus active stored addon agent definitions in deterministic order. */
    public static List<AiAgentSpec> roles(Env env) {
        if (env == null || env.reg == null) return List.of();
        List<AiAgentSpec> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (AiAgentSpec spec : env.reg.ai.roles())
            if (seen.add(spec.name())) out.add(spec);
        if (env.reg.model(AGENT_MODEL) == null) return List.copyOf(out);
        Env sys = env.sudo();
        List<Integer> ids = new ArrayList<>
                (sys.search(AGENT_MODEL, List.of(List.of("active", "=", true))));
        ids.sort(Integer::compareTo);
        for (int id : ids) {
            List<Map<String, Object>> rows = sys.read(AGENT_MODEL, List.of(id), AGENT_FIELDS);
            if (rows.isEmpty()) continue;
            try {
                AiAgentSpec spec = roleFromRow(rows.get(0));
                if (seen.add(spec.name())) out.add(spec);
            } catch (RuntimeException ignored) {
                // Malformed stored definitions fail closed and are not routable.
            }
        }
        return List.copyOf(out);
    }

    /** Resolves one role name from the registry generation or active stored definitions. */
    public static AiAgentSpec role(Env env, String name) {
        if (env == null || env.reg == null || name == null || name.isBlank()) return null;
        AiAgentSpec spec = env.reg.ai.role(name);
        if (spec != null) return spec;
        for (AiAgentSpec candidate : roles(env))
            if (candidate.name().equals(name)) return candidate;
        return null;
    }

    private static AiAgentSpec roleFromRow(Map<String, Object> row) {
        String handoff = str(row.get("handoff_policy"));
        if (handoff == null || handoff.isBlank()) handoff = "human";
        return new AiAgentSpec(str(row.get("name")), str(row.get("description")),
                str(row.get("message_kind")), str(row.get("domain")), str(row.get("model")),
                str(row.get("xmlid")), parseTools(row.get("allowed_tools")),
                str(row.get("provider_name")), handoff);
    }

    private static List<String> parseTools(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof Collection<?> values) {
            for (Object value : values)
                if (value != null) out.add(String.valueOf(value).trim());
            return out;
        }
        if (raw == null) return out;
        for (String part : String.valueOf(raw).split("[,\\r\\n]+")) {
            String tool = part.trim();
            if (!tool.isEmpty()) out.add(tool);
        }
        return out;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    /** Provisions or resolves the dedicated res.users principal for one role. */
    public static int provision(Env env, AiAgentSpec spec) throws Exception {
        if (env == null || spec == null) throw new IllegalArgumentException("env and spec are required");
        int existing = uidFor(env, spec.name());
        if (existing > 0) return existing;
        Env sys = new Env(env.reg, env.store);
        if (sys.reg.model(ResDefs.RES_USERS) == null)
            throw new IllegalArgumentException("res.users model is not registered");
        List<Integer> companies = sys.search(ResDefs.RES_COMPANY, List.of());
        if (companies.isEmpty())
            throw new IllegalStateException("a company is required to provision an agent user");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("login", spec.agentLogin());
        vals.put("name", spec.description());
        vals.put("company_id", companies.get(0));
        vals.put("company_ids", List.of(companies.get(0)));
        vals.put("active", true);
        return sys.create(ResDefs.RES_USERS, vals);
    }

    /** Returns the role's dedicated uid, or 0 when no principal is provisioned. */
    public static int uidFor(Env env, String roleName) {
        if (env == null || roleName == null || roleName.isBlank()) return 0;
        Env sys = new Env(env.reg, env.store);
        if (sys.reg.model(ResDefs.RES_USERS) == null) return 0;
        List<Integer> ids = sys.search(ResDefs.RES_USERS,
                Query.of().domain(List.of(List.of("login", "=", LOGIN_PREFIX + roleName))));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    /** Withdraws a role's agent user when its role declaration is absent from this generation. */
    public static void withdraw(Env env, String roleName) {
        if (env == null || roleName == null) return;
        if (role(env, roleName) != null) return;
        Env sys = new Env(env.reg, env.store);
        if (sys.reg.model(ResDefs.RES_USERS) == null) return;
        List<Integer> ids = sys.search(ResDefs.RES_USERS,
                Query.of().domain(List.of(List.of("login", "=", LOGIN_PREFIX + roleName))));
        if (!ids.isEmpty()) sys.unlink(ResDefs.RES_USERS, ids);
    }

    /** Withdraws agent principals whose roles were removed in the caller's generation. */
    public static void withdrawUninstalled(Env env) {
        if (env == null || env.reg.model(ResDefs.RES_USERS) == null) return;
        Set<String> names = new LinkedHashSet<>();
        for (AiAgentSpec spec : roles(env)) names.add(spec.name());
        Env sys = new Env(env.reg, env.store);
        List<Integer> ids = sys.search(ResDefs.RES_USERS,
                Query.of().domain(List.of(List.of("login", "like", LOGIN_PREFIX + "%"))));
        for (Map<String, Object> row : sys.read(ResDefs.RES_USERS, ids, List.of("id", "login"))) {
            String login = String.valueOf(row.get("login"));
            if (!login.startsWith(LOGIN_PREFIX)) continue;
            String name = login.substring(LOGIN_PREFIX.length());
            if (!names.contains(name)) sys.unlink(ResDefs.RES_USERS,
                    List.of(((Number) row.get("id")).intValue()));
        }
    }

    /** Two-layer ACL intersection: both implementations must allow every operation. */
    public static AccessControl intersect(AccessControl agentAcl, AccessControl humanAcl) {
        if (agentAcl == null) return humanAcl;
        if (humanAcl == null) return agentAcl;
        return new AccessControl() {
            @Override public void checkModel(Env env, String model, String mode) {
                agentAcl.checkModel(env, model, mode);
                humanAcl.checkModel(env, model, mode);
            }
            @Override public void checkFields(Env env, String model,
                                              Collection<String> fields, String mode) {
                agentAcl.checkFields(env, model, fields, mode);
                humanAcl.checkFields(env, model, fields, mode);
            }
            @Override public Set<String> visibleFields(Env env, String model) {
                Set<String> out = new java.util.LinkedHashSet<>(agentAcl.visibleFields(env, model));
                out.retainAll(humanAcl.visibleFields(env, model));
                return Set.copyOf(out);
            }
            @Override public Set<String> writableFields(Env env, String model) {
                Set<String> out = new java.util.LinkedHashSet<>(agentAcl.writableFields(env, model));
                out.retainAll(humanAcl.writableFields(env, model));
                return Set.copyOf(out);
            }
            @Override public void checkRecords(Env env, String model,
                                               Collection<Integer> ids, String mode) {
                agentAcl.checkRecords(env, model, ids, mode);
                humanAcl.checkRecords(env, model, ids, mode);
            }
            @Override public void checkCreate(Env env, String model, int id) {
                agentAcl.checkCreate(env, model, id);
                humanAcl.checkCreate(env, model, id);
            }
            @Override public List<Object> ruleDomain(Env env, String model, String mode) {
                List<Object> a = agentAcl.ruleDomain(env, model, mode);
                List<Object> b = humanAcl.ruleDomain(env, model, mode);
                if (a == null || a.isEmpty()) return b;
                if (b == null || b.isEmpty()) return a;
                return List.of("&", a, b);
            }
        };
    }

    /** R49: runs an agent objective on the agent uid ∩ delegating human uid ACL intersection. */
    public static Env delegatedEnv(Env env, int agentUid, int onBehalfOfUid) {
        return delegatedEnv(env, agentUid, onBehalfOfUid, null);
    }

    /** Delegated Env with an optional injected human ACL (used by ACL intersection tests). */
    public static Env delegatedEnv(Env env, int agentUid, int onBehalfOfUid,
                                   AccessControl humanControl) {
        if (env == null || agentUid <= 0)
            throw new IllegalArgumentException("env and agent uid are required");
        AccessControl agentAcl = uidBound(env, agentUid, null);
        AccessControl humanAcl = onBehalfOfUid > 0
                ? uidBound(env, onBehalfOfUid, humanControl) : null;
        return new Env(env.reg, env.store, agentUid, intersect(agentAcl, humanAcl))
                .withContext(Map.of("skip_agent_trigger", true));
    }

    /** Binds an AccessControl evaluation to a fixed uid, independent of the caller's Env. */
    private static AccessControl uidBound(Env env, int uid, AccessControl override) {
        AccessControl delegate = override == null ? new AclService() : override;
        return new AccessControl() {
            private Env asUid(Env caller) {
                return new Env(caller.reg, caller.store, uid, null);
            }
            @Override public void checkModel(Env caller, String model, String mode) {
                delegate.checkModel(asUid(caller), model, mode);
            }
            @Override public void checkFields(Env caller, String model,
                                              Collection<String> fields, String mode) {
                delegate.checkFields(asUid(caller), model, fields, mode);
            }
            @Override public Set<String> visibleFields(Env caller, String model) {
                return delegate.visibleFields(asUid(caller), model);
            }
            @Override public Set<String> writableFields(Env caller, String model) {
                return delegate.writableFields(asUid(caller), model);
            }
            @Override public void checkRecords(Env caller, String model,
                                               Collection<Integer> ids, String mode) {
                delegate.checkRecords(asUid(caller), model, ids, mode);
            }
            @Override public void checkCreate(Env caller, String model, int id) {
                delegate.checkCreate(asUid(caller), model, id);
            }
            @Override public List<Object> ruleDomain(Env caller, String model, String mode) {
                return delegate.ruleDomain(asUid(caller), model, mode);
            }
        };
    }

    /** Resolves the agent's own ACL from three-layer ir.model.access / ir.rule when present. */
    public static AccessControl agentAcl(Env env) {
        if (env != null && env.reg.model(jodoo.core.ir.AclDefs.IR_MODEL_ACCESS) != null)
            return new AclService();
        return null;
    }
}
