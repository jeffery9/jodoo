package jodoo.addons.message_center.models;

import jodoo.addons.hr.models.HrDefs;
import jodoo.core.meta.Model;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Channel-agnostic inbound message management center over
 * {@code mail.inbound.message}.
 *
 * <p>Messages from every channel (email, SMS, HTTP webhooks and others) are
 * listed with safe summaries and opened with their linked business record.
 * Access is controlled by the message scope (public, unit, restricted,
 * private), its owner, its assigned hr organization unit and explicit
 * user/unit grants with {@code read} or {@code manage} levels.</p>
 */
public final class MessageCenterService {
    public static final List<String> SCOPES = List.of("public", "unit", "restricted", "private");
    public static final List<String> LEVELS = List.of("read", "manage");
    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 200;
    private static final int MAX_ANCESTOR_DEPTH = 64;
    private static final List<String> SUMMARY_FIELDS = List.of("id", "envelope_id", "channel",
            "sender", "subject", "state", "access_scope", "owner_id", "assigned_unit_id",
            "route_model", "route_res_id");
    private static final List<String> OPEN_FIELDS = List.of("envelope_id", "channel", "sender",
            "recipients", "subject", "body", "correlation_id", "state", "reason",
            "route_model", "route_res_id", "retry_count", "access_scope", "owner_id",
            "assigned_unit_id");

    private MessageCenterService() {}

    /** Lists readable messages with optional channel and state filters, ordered by id. */
    public static List<Map<String, Object>> list(Env env, String channel, String state, int limit)
            throws Exception {
        requireMessageModel(env);
        int safeLimit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<Object> conditions = new ArrayList<>();
        if (channel != null && !channel.isBlank())
            conditions.add(List.of("channel", "=", channel.trim()));
        if (state != null && !state.isBlank())
            conditions.add(List.of("state", "=", state.trim()));
        Query query = Query.of();
        if (!conditions.isEmpty()) query = query.domain(conditions);
        List<Map<String, Object>> rows = env.searchRead(MessageCenterDefs.MESSAGE, query,
                SUMMARY_FIELDS);
        List<Map<String, Object>> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator.comparingInt(row -> intOf(row.get("id"), 0)));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : sorted) {
            if (out.size() >= safeLimit) break;
            if (!canRead(env, row, env.uid)) continue;
            out.add(summary(row));
        }
        return List.copyOf(out);
    }

    /** Opens one readable message with its body and linked business records. */
    public static Map<String, Object> open(Env env, int messageId) throws Exception {
        requireMessageModel(env);
        Map<String, Object> row = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canRead(env, row, env.uid))
            throw new IllegalStateException("not allowed to read inbound message");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", messageId);
        for (String field : OPEN_FIELDS) out.put(field, row.get(field));
        out.put("linked_records", linkedRecords(env, row));
        return out;
    }

    /** Changes the access scope; the unit scope requires an assigned organization unit. */
    public static boolean setAccessScope(Env env, int messageId, String scope) throws Exception {
        requireMessageModel(env);
        if (scope == null || !SCOPES.contains(scope))
            throw new IllegalArgumentException("unsupported message access scope: " + scope);
        Map<String, Object> message = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canManage(env, message, env.uid))
            throw new IllegalStateException("not allowed to change message access scope");
        if ("unit".equals(scope) && intOf(message.get("assigned_unit_id"), 0) <= 0)
            throw new IllegalStateException("message unit is required for unit scope");
        if (scope.equals(str(message.get("access_scope")))) return true;
        env.write(MessageCenterDefs.MESSAGE, List.of(messageId), Map.of("access_scope", scope));
        return true;
    }

    /** Assigns or clears the organization unit used by the unit scope. */
    public static boolean assignUnit(Env env, int messageId, int unitId) throws Exception {
        requireMessageModel(env);
        Map<String, Object> message = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canManage(env, message, env.uid))
            throw new IllegalStateException("not allowed to assign message unit");
        if (unitId > 0) requireExists(env, HrDefs.ORG_UNIT, unitId);
        int current = intOf(message.get("assigned_unit_id"), 0);
        if (unitId <= 0 && current > 0 && "unit".equals(str(message.get("access_scope"))))
            throw new IllegalStateException("cannot clear unit while access scope is unit");
        if (unitId <= 0 && current <= 0) return true;
        if (unitId > 0 && current == unitId) return true;
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("assigned_unit_id", unitId > 0 ? unitId : null);
        env.write(MessageCenterDefs.MESSAGE, List.of(messageId), patch);
        return true;
    }

    /** Transfers ownership of the message to another user; only managers may transfer. */
    public static boolean assignOwner(Env env, int messageId, int userId) throws Exception {
        requireMessageModel(env);
        Map<String, Object> message = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canManage(env, message, env.uid))
            throw new IllegalStateException("not allowed to assign message owner");
        if (userId <= 0) throw new IllegalArgumentException("message owner is required");
        requireExists(env, "res.users", userId);
        env.write(MessageCenterDefs.MESSAGE, List.of(messageId), Map.of("owner_id", userId));
        return true;
    }

    /** Grants read or manage access to one organization unit or one user. */
    public static int grantAccess(Env env, int messageId, int unitId, int userId, String level)
            throws Exception {
        requireMessageModel(env);
        requireAccessModel(env);
        Map<String, Object> message = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canManage(env, message, env.uid))
            throw new IllegalStateException("not allowed to grant message access");
        if ((unitId > 0) == (userId > 0))
            throw new IllegalArgumentException("exactly one access target is required");
        String actualLevel = level == null || level.isBlank() ? "read" : level;
        if (!LEVELS.contains(actualLevel))
            throw new IllegalArgumentException("unsupported message access level: " + actualLevel);
        if (unitId > 0) requireExists(env, HrDefs.ORG_UNIT, unitId);
        if (userId > 0) requireExists(env, "res.users", userId);
        List<Object> conditions = new ArrayList<>();
        conditions.add(List.of("message_id", "=", messageId));
        conditions.add(unitId > 0 ? List.of("unit_id", "=", unitId)
                : List.of("user_id", "=", userId));
        List<Integer> existing = env.search(MessageCenterDefs.ACCESS, Query.of().domain(conditions));
        if (!existing.isEmpty()) {
            int accessId = existing.get(0);
            Map<String, Object> row = load(env, MessageCenterDefs.ACCESS, accessId);
            if (!actualLevel.equals(str(row.get("level"))))
                env.write(MessageCenterDefs.ACCESS, List.of(accessId), Map.of("level", actualLevel));
            return accessId;
        }
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("message_id", messageId);
        if (unitId > 0) vals.put("unit_id", unitId);
        if (userId > 0) vals.put("user_id", userId);
        vals.put("level", actualLevel);
        return env.create(MessageCenterDefs.ACCESS, vals);
    }

    /** Revokes one explicit message access grant. */
    public static boolean revokeAccess(Env env, int accessId) throws Exception {
        requireMessageModel(env);
        requireAccessModel(env);
        Map<String, Object> access = load(env, MessageCenterDefs.ACCESS, accessId);
        int messageId = intOf(access.get("message_id"), 0);
        Map<String, Object> message = load(env, MessageCenterDefs.MESSAGE, messageId);
        if (!canManage(env, message, env.uid))
            throw new IllegalStateException("not allowed to revoke message access");
        env.unlink(MessageCenterDefs.ACCESS, List.of(accessId));
        return true;
    }

    /** True when the user can read the message under scope, ownership or grants. */
    public static boolean canRead(Env env, int messageId, int uid) throws Exception {
        requireMessageModel(env);
        return canRead(env, load(env, MessageCenterDefs.MESSAGE, messageId), uid);
    }

    /** True when the user owns the message, is superuser or holds a manage grant. */
    public static boolean canManage(Env env, int messageId, int uid) throws Exception {
        requireMessageModel(env);
        return canManage(env, load(env, MessageCenterDefs.MESSAGE, messageId), uid);
    }

    /** True when the user has an active hr assignment in the unit or a descendant. */
    public static boolean userInUnit(Env env, int unitId, int uid) throws Exception {
        if (env == null || unitId <= 0 || uid <= 0) return false;
        if (uid == Env.SUPERUSER_ID) return true;
        if (env.reg.model(HrDefs.EMPLOYEE) == null || env.reg.model(HrDefs.ASSIGNMENT) == null
                || env.reg.model(HrDefs.ORG_UNIT) == null) return false;
        Env sys = env.sudo();
        List<Map<String, Object>> employees = sys.searchRead(HrDefs.EMPLOYEE,
                Query.of().activeTest(false).domain(List.of(
                        List.of("user_id", "=", uid), List.of("active", "=", true))),
                List.of("id"));
        for (Map<String, Object> employee : employees) {
            int employeeId = intOf(employee.get("id"), 0);
            if (employeeId <= 0) continue;
            List<Map<String, Object>> assignments = sys.searchRead(HrDefs.ASSIGNMENT,
                    Query.of().domain(List.of(
                            List.of("employee_id", "=", employeeId),
                            List.of("state", "=", "active"))),
                    List.of("unit_id"));
            for (Map<String, Object> assignment : assignments) {
                int assignedUnit = intOf(assignment.get("unit_id"), 0);
                if (assignedUnit > 0 && isAncestorOrSelf(sys, unitId, assignedUnit)) return true;
            }
        }
        return false;
    }

    private static boolean canRead(Env env, Map<String, Object> message, int uid) {
        if (uid == Env.SUPERUSER_ID) return true;
        try {
            if (canManage(env, message, uid)) return true;
            String scope = str(message.get("access_scope"));
            if ("public".equals(scope)) return true;
            int messageId = intOf(message.get("id"), 0);
            if (messageId <= 0) return false;
            for (Map<String, Object> grant : grantsOf(env, messageId)) {
                if (grantMatches(env, grant, uid, null)) return true;
            }
            if ("unit".equals(scope)) {
                int unitId = intOf(message.get("assigned_unit_id"), 0);
                if (unitId > 0 && userInUnit(env, unitId, uid)) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean canManage(Env env, Map<String, Object> message, int uid)
            throws Exception {
        if (uid == Env.SUPERUSER_ID) return true;
        int owner = intOf(message.get("owner_id"), 0);
        if (owner > 0 && owner == uid) return true;
        int messageId = intOf(message.get("id"), 0);
        if (messageId <= 0) return false;
        for (Map<String, Object> grant : grantsOf(env, messageId)) {
            if (grantMatches(env, grant, uid, "manage")) return true;
        }
        return false;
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

    private static List<Map<String, Object>> grantsOf(Env env, int messageId) {
        if (env.reg.model(MessageCenterDefs.ACCESS) == null) return List.of();
        try {
            return env.sudo().searchRead(MessageCenterDefs.ACCESS,
                    Query.of().domain(List.of(List.of("message_id", "=", messageId))),
                    List.of());
        } catch (Exception e) {
            return List.of();
        }
    }

    private static Map<String, Object> summary(Map<String, Object> row) {
        Map<String, Object> safe = new LinkedHashMap<>();
        for (String field : List.of("id", "envelope_id", "channel", "sender", "subject",
                "state", "access_scope", "owner_id", "assigned_unit_id"))
            safe.put(field, row.get(field));
        String routeModel = str(row.get("route_model"));
        safe.put("linked_model", routeModel == null || routeModel.isBlank() ? null : routeModel);
        safe.put("linked_res_id", intOf(row.get("route_res_id"), 0));
        return safe;
    }

    private static List<Map<String, Object>> linkedRecords(Env env, Map<String, Object> row) {
        String model = str(row.get("route_model"));
        int resId = intOf(row.get("route_res_id"), 0);
        if (model == null || model.isBlank() || resId <= 0) return List.of();
        Map<String, Object> link = new LinkedHashMap<>();
        link.put("model", model);
        link.put("res_id", resId);
        Model meta = env.reg.model(model);
        if (meta == null || meta.abstractModel) {
            link.put("name", null);
            link.put("accessible", false);
            link.put("missing", true);
            return List.of(link);
        }
        boolean missing;
        try {
            missing = env.sudo().searchRead(model, Query.of().activeTest(false)
                    .domain(List.of(List.of("id", "=", resId))).limit(1),
                    List.of("id")).isEmpty();
        } catch (Exception e) {
            missing = true;
        }
        String name = null;
        boolean accessible = false;
        if (!missing) {
            String displayField = displayField(meta);
            try {
                Object value = env.read(model, resId, displayField);
                name = value == null ? "" : String.valueOf(value);
                accessible = true;
            } catch (AccessError e) {
                accessible = false;
                name = null;
            } catch (RuntimeException e) {
                accessible = false;
                name = null;
            }
        }
        link.put("name", name);
        link.put("accessible", accessible);
        link.put("missing", missing);
        return List.of(link);
    }

    private static String displayField(Model meta) {
        if (meta.recName != null && meta.fields.containsKey(meta.recName)) return meta.recName;
        if (meta.fields.containsKey("name")) return "name";
        for (String field : meta.fieldOrder())
            if (!"id".equals(field)) return field;
        return "id";
    }

    private static boolean isAncestorOrSelf(Env env, int ancestorId, int descendantId)
            throws Exception {
        int current = descendantId;
        Set<Integer> seen = new HashSet<>();
        for (int depth = 0; depth < MAX_ANCESTOR_DEPTH && current > 0 && seen.add(current); depth++) {
            if (current == ancestorId) return true;
            List<Map<String, Object>> rows = env.searchRead(HrDefs.ORG_UNIT,
                    Query.of().activeTest(false)
                            .domain(List.of(List.of("id", "=", current))).limit(1),
                    List.of("parent_id"));
            if (rows.isEmpty()) return false;
            current = intOf(rows.get(0).get("parent_id"), 0);
        }
        return false;
    }

    private static void requireMessageModel(Env env) {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (env.reg.model(MessageCenterDefs.MESSAGE) == null)
            throw new IllegalStateException("mail.inbound.message model is not installed");
    }

    private static void requireAccessModel(Env env) {
        if (env.reg.model(MessageCenterDefs.ACCESS) == null)
            throw new IllegalStateException("mail.inbound.message.access model is not installed");
    }

    private static void requireExists(Env env, String model, int id) throws Exception {
        if (env.reg.model(model) == null)
            throw new IllegalArgumentException("unknown " + model + ": #" + id);
        List<Map<String, Object>> rows = env.sudo().searchRead(model,
                Query.of().activeTest(false)
                        .domain(List.of(List.of("id", "=", id))).limit(1),
                List.of("id"));
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown " + model + ": #" + id);
    }

    private static Map<String, Object> load(Env env, String model, int id) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (env.reg.model(model) == null)
            throw new IllegalArgumentException("unknown " + model + ": #" + id);
        List<Map<String, Object>> rows = env.searchRead(model,
                Query.of().activeTest(false)
                        .domain(List.of(List.of("id", "=", id))).limit(1),
                List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown " + model + ": #" + id);
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        row.putIfAbsent("id", id);
        return row;
    }

    private static int intOf(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
