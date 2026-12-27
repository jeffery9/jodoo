package jodoo.addons.document.models;

import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Organization membership, document access scopes and explicit grants. */
public final class DocumentAccessService {
    public static final List<String> SCOPES = List.of("public", "unit", "restricted", "private");
    public static final List<String> LEVELS = List.of("read", "execute");
    public static final List<String> ROLES = List.of("member", "manager");

    private DocumentAccessService() {}

    /** Adds a user membership to an organization unit; duplicate membership is idempotent. */
    public static int addMember(Env env, int unitId, int userId, String role) throws Exception {
        load(env, DocumentDefs.ORG_UNIT, unitId);
        load(env, "res.users", userId);
        String actualRole = role == null || role.isBlank() ? "member" : role;
        if (!ROLES.contains(actualRole))
            throw new IllegalArgumentException("unsupported organization role: " + actualRole);
        List<Integer> existing = env.search(DocumentDefs.ORG_MEMBER, Query.of().domain(List.of(
                List.of("unit_id", "=", unitId),
                List.of("user_id", "=", userId))));
        if (!existing.isEmpty()) return existing.get(0);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("unit_id", unitId);
        vals.put("user_id", userId);
        vals.put("role", actualRole);
        return env.create(DocumentDefs.ORG_MEMBER, vals);
    }

    /** Grants read or execute access to one unit or one user; only managers may grant. */
    public static int grantAccess(Env env, int documentId, int unitId, int userId, String level)
            throws Exception {
        Map<String, Object> document = load(env, DocumentDefs.DOCUMENT, documentId);
        if (!canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to grant document access");
        if ((unitId > 0) == (userId > 0))
            throw new IllegalArgumentException("exactly one access target is required");
        String actualLevel = level == null || level.isBlank() ? "read" : level;
        if (!LEVELS.contains(actualLevel))
            throw new IllegalArgumentException("unsupported access level: " + actualLevel);
        if (unitId > 0) load(env, DocumentDefs.ORG_UNIT, unitId);
        if (userId > 0) load(env, "res.users", userId);
        List<Object> conditions = new java.util.ArrayList<>();
        conditions.add(List.of("document_id", "=", documentId));
        conditions.add(unitId > 0 ? List.of("unit_id", "=", unitId)
                : List.of("user_id", "=", userId));
        List<Integer> existing = env.search(DocumentDefs.ACCESS, Query.of().domain(conditions));
        int accessId;
        if (!existing.isEmpty()) {
            accessId = existing.get(0);
            if (!actualLevel.equals(str(load(env, DocumentDefs.ACCESS, accessId).get("level"))))
                env.write(DocumentDefs.ACCESS, List.of(accessId), Map.of("level", actualLevel));
        } else {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("document_id", documentId);
            if (unitId > 0) vals.put("unit_id", unitId);
            if (userId > 0) vals.put("user_id", userId);
            vals.put("level", actualLevel);
            accessId = env.create(DocumentDefs.ACCESS, vals);
        }
        DocumentAuditService.record(env, documentId, "access_granted",
                str(document.get("workflow_state")), str(document.get("workflow_state")),
                DocumentDefs.ACCESS, accessId,
                (unitId > 0 ? "unit:" + unitId : "user:" + userId) + ":" + actualLevel);
        return accessId;
    }

    /** Revokes one explicit grant and audits the removal. */
    public static boolean revokeAccess(Env env, int accessId) throws Exception {
        Map<String, Object> access = load(env, DocumentDefs.ACCESS, accessId);
        int documentId = intOf(access.get("document_id"), 0);
        Map<String, Object> document = load(env, DocumentDefs.DOCUMENT, documentId);
        if (!canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to revoke document access");
        env.unlink(DocumentDefs.ACCESS, List.of(accessId));
        DocumentAuditService.record(env, documentId, "access_revoked",
                str(document.get("workflow_state")), str(document.get("workflow_state")),
                DocumentDefs.ACCESS, accessId, "access #" + accessId);
        return true;
    }

    /** Changes the document access scope and audits the change. */
    public static boolean setScope(Env env, int documentId, String scope) throws Exception {
        if (scope == null || !SCOPES.contains(scope))
            throw new IllegalArgumentException("unsupported document access scope: " + scope);
        Map<String, Object> document = load(env, DocumentDefs.DOCUMENT, documentId);
        if (!canManage(env, document, env.uid))
            throw new IllegalStateException("not allowed to change document access scope");
        String previous = str(document.get("access_scope"));
        if (scope.equals(previous)) return true;
        env.write(DocumentDefs.DOCUMENT, List.of(documentId), Map.of("access_scope", scope));
        DocumentAuditService.record(env, documentId, "scope_changed",
                str(document.get("workflow_state")), str(document.get("workflow_state")),
                DocumentDefs.DOCUMENT, documentId, previous + " -> " + scope);
        return true;
    }

    /** True when the user can read the document under scope, grants or distribution. */
    public static boolean canRead(Env env, int documentId, int uid) throws Exception {
        Map<String, Object> document = load(env, DocumentDefs.DOCUMENT, documentId);
        return canRead(env, document, uid);
    }

    /** True when the user can execute the document under management, grants or distribution. */
    public static boolean canExecute(Env env, int documentId, int uid) throws Exception {
        Map<String, Object> document = load(env, DocumentDefs.DOCUMENT, documentId);
        return canExecute(env, document, uid);
    }

    /** True when the user is a member of the unit or one of its descendants. */
    public static boolean userInUnit(Env env, int unitId, int uid) throws Exception {
        if (unitId <= 0 || uid <= 0) return false;
        if (uid == Env.SUPERUSER_ID) return true;
        if (env.reg.model(DocumentDefs.ORG_MEMBER) == null) return false;
        List<Map<String, Object>> memberships = env.searchRead(DocumentDefs.ORG_MEMBER,
                Query.of().domain(List.of(List.of("user_id", "=", uid))), List.of("unit_id"));
        for (Map<String, Object> membership : memberships) {
            int memberUnit = intOf(membership.get("unit_id"), 0);
            if (memberUnit > 0 && isAncestorOrSelf(env, unitId, memberUnit)) return true;
        }
        return false;
    }

    private static boolean canRead(Env env, Map<String, Object> document, int uid) {
        if (uid == Env.SUPERUSER_ID) return true;
        try {
            int documentId = intOf(document.get("id"), 0);
            if (documentId <= 0) return false;
            int owner = intOf(document.get("owner_id"), 0);
            if (owner > 0 && owner == uid) return true;
            String scope = str(document.get("access_scope"));
            if ("public".equals(scope)) return true;
            if ("unit".equals(scope)) {
                int authorUnit = intOf(document.get("author_unit_id"), 0);
                if (authorUnit > 0 && userInUnit(env, authorUnit, uid)) return true;
            }
            for (Map<String, Object> grant : grantsOf(env, documentId)) {
                if (grantMatches(env, grant, uid, null)) return true;
            }
            for (Map<String, Object> distribution : distributionsOf(env, documentId)) {
                int unitId = intOf(distribution.get("unit_id"), 0);
                if (unitId > 0 && userInUnit(env, unitId, uid)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean canExecute(Env env, Map<String, Object> document, int uid) {
        if (uid == Env.SUPERUSER_ID) return true;
        try {
            int documentId = intOf(document.get("id"), 0);
            if (documentId <= 0) return false;
            if (canManage(env, document, uid)) return true;
            for (Map<String, Object> grant : grantsOf(env, documentId)) {
                if (grantMatches(env, grant, uid, "execute")) return true;
            }
            for (Map<String, Object> distribution : distributionsOf(env, documentId)) {
                int unitId = intOf(distribution.get("unit_id"), 0);
                if (unitId > 0 && userInUnit(env, unitId, uid)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** True when the user owns the document, belongs to its author unit or is superuser. */
    public static boolean canManage(Env env, Map<String, Object> document, int uid)
            throws Exception {
        if (uid == Env.SUPERUSER_ID) return true;
        int owner = intOf(document.get("owner_id"), 0);
        if (owner > 0 && owner == uid) return true;
        int authorUnit = intOf(document.get("author_unit_id"), 0);
        return authorUnit > 0 && userInUnit(env, authorUnit, uid);
    }

    private static boolean grantMatches(Env env, Map<String, Object> grant, int uid,
                                        String requiredLevel) throws Exception {
        String level = str(grant.get("level"));
        if (requiredLevel != null && !requiredLevel.equals(level)) return false;
        int userId = intOf(grant.get("user_id"), 0);
        if (userId > 0) return userId == uid;
        int unitId = intOf(grant.get("unit_id"), 0);
        return unitId > 0 && userInUnit(env, unitId, uid);
    }

    private static List<Map<String, Object>> grantsOf(Env env, int documentId) throws Exception {
        if (env.reg.model(DocumentDefs.ACCESS) == null) return List.of();
        return env.searchRead(DocumentDefs.ACCESS,
                Query.of().domain(List.of(List.of("document_id", "=", documentId))), List.of());
    }

    private static List<Map<String, Object>> distributionsOf(Env env, int documentId)
            throws Exception {
        if (env.reg.model(DocumentDefs.DISTRIBUTION) == null) return List.of();
        return env.searchRead(DocumentDefs.DISTRIBUTION,
                Query.of().domain(List.of(List.of("document_id", "=", documentId))), List.of());
    }

    private static boolean isAncestorOrSelf(Env env, int ancestorId, int descendantId)
            throws Exception {
        int current = descendantId;
        Set<Integer> seen = new HashSet<>();
        for (int depth = 0; depth < 64 && current > 0 && seen.add(current); depth++) {
            if (current == ancestorId) return true;
            List<Map<String, Object>> rows = env.searchRead(DocumentDefs.ORG_UNIT,
                    Query.of().domain(List.of(List.of("id", "=", current))).limit(1),
                    List.of("parent_id"));
            if (rows.isEmpty()) return false;
            current = intOf(rows.get(0).get("parent_id"), 0);
        }
        return false;
    }

    static Map<String, Object> load(Env env, String model, int id) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        List<Map<String, Object>> rows = env.searchRead(model,
                Query.of().domain(List.of(List.of("id", "=", id))).limit(1), List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown " + model + ": #" + id);
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        row.putIfAbsent("id", id);
        return row;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
