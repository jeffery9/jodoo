package jodoo.core.agent;

import jodoo.core.ir.AclService;
import jodoo.core.res.ResDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.Collection;
import java.util.LinkedHashMap;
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

    private AgentRoleService() {}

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
        if (env.reg.ai.role(roleName) != null) return;
        Env sys = new Env(env.reg, env.store);
        if (sys.reg.model(ResDefs.RES_USERS) == null) return;
        List<Integer> ids = sys.search(ResDefs.RES_USERS,
                Query.of().domain(List.of(List.of("login", "=", LOGIN_PREFIX + roleName))));
        if (!ids.isEmpty()) sys.unlink(ResDefs.RES_USERS, ids);
    }

    /** Withdraws agent principals whose roles were removed in the caller's generation. */
    public static void withdrawUninstalled(Env env) {
        if (env == null || env.reg.model(ResDefs.RES_USERS) == null) return;
        Env sys = new Env(env.reg, env.store);
        List<Integer> ids = sys.search(ResDefs.RES_USERS,
                Query.of().domain(List.of(List.of("login", "like", LOGIN_PREFIX + "%"))));
        for (Map<String, Object> row : sys.read(ResDefs.RES_USERS, ids, List.of("id", "login"))) {
            String login = String.valueOf(row.get("login"));
            if (!login.startsWith(LOGIN_PREFIX)) continue;
            String name = login.substring(LOGIN_PREFIX.length());
            if (env.reg.ai.role(name) == null) sys.unlink(ResDefs.RES_USERS,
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
