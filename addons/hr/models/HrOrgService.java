package jodoo.addons.hr.models;

import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Organization unit hierarchy, employee assignment and reporting activities. */
public final class HrOrgService {
    public static final int MAX_NAME_LENGTH = 256;
    public static final int MAX_CODE_LENGTH = 64;
    public static final int MAX_REASON_LENGTH = 2000;
    public static final int MAX_DEPTH = 64;
    public static final List<String> ROLES = List.of("member", "manager");

    private HrOrgService() {}

    /** Creates one organization unit with a unique code and an optional active parent. */
    public static int createUnit(Env env, Map<String, Object> vals) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (vals == null) throw new IllegalArgumentException("unit values are required");
        Map<String, Object> clean = new LinkedHashMap<>(vals);
        String name = trimmed(clean.get("name"));
        String code = trimmed(clean.get("code"));
        if (name == null || name.isEmpty())
            throw new IllegalArgumentException("unit name is required");
        if (code == null || code.isEmpty())
            throw new IllegalArgumentException("unit code is required");
        if (name.length() > MAX_NAME_LENGTH)
            throw new IllegalArgumentException("unit name is too long");
        if (code.length() > MAX_CODE_LENGTH)
            throw new IllegalArgumentException("unit code is too long");
        clean.put("name", name);
        clean.put("code", code);
        int parentId = intOf(clean.get("parent_id"), 0);
        if (parentId > 0) {
            Map<String, Object> parent = load(env, HrDefs.ORG_UNIT, parentId);
            if (!active(parent))
                throw new IllegalStateException("parent unit is not active");
            clean.put("parent_id", parentId);
        } else {
            clean.remove("parent_id");
        }
        List<Integer> duplicate = env.search(HrDefs.ORG_UNIT, Query.of().activeTest(false)
                .domain(List.of(List.of("code", "=", code))));
        if (!duplicate.isEmpty())
            throw new IllegalArgumentException("unit code already exists: " + code);
        return env.create(HrDefs.ORG_UNIT, clean);
    }

    /** Moves an active unit under another active unit without creating a hierarchy cycle. */
    public static boolean reparent(Env env, int unitId, Object parentId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> unit = load(env, HrDefs.ORG_UNIT, unitId);
        if (!active(unit))
            throw new IllegalStateException("archived unit cannot be reparented");
        int newParentId = intOf(parentId, 0);
        if (newParentId <= 0)
            throw new IllegalArgumentException("parent unit is required");
        if (newParentId == unitId)
            throw new IllegalArgumentException("unit cannot be its own parent");
        Map<String, Object> parent = load(env, HrDefs.ORG_UNIT, newParentId);
        if (!active(parent))
            throw new IllegalStateException("parent unit is not active");
        if (isAncestorOrSelf(env, unitId, newParentId))
            throw new IllegalArgumentException("cannot move a unit under its descendant");
        return env.inTransaction(() -> {
            env.write(HrDefs.ORG_UNIT, List.of(unitId), Map.of("parent_id", newParentId));
            return true;
        });
    }

    /** Archives a unit only when it has no active children, employees or assignments. */
    public static boolean archiveUnit(Env env, int unitId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> unit = load(env, HrDefs.ORG_UNIT, unitId);
        if (!active(unit)) return true;
        List<Integer> activeChildren = env.search(HrDefs.ORG_UNIT, Query.of().activeTest(false)
                .domain(List.of(List.of("parent_id", "=", unitId),
                        List.of("active", "=", true))));
        if (!activeChildren.isEmpty())
            throw new IllegalStateException("unit has active child units");
        List<Integer> activeEmployees = env.search(HrDefs.EMPLOYEE, Query.of().activeTest(false)
                .domain(List.of(List.of("unit_id", "=", unitId),
                        List.of("active", "=", true))));
        if (!activeEmployees.isEmpty())
            throw new IllegalStateException("unit has active employees");
        List<Integer> activeAssignments = env.search(HrDefs.ASSIGNMENT, Query.of()
                .domain(List.of(List.of("unit_id", "=", unitId),
                        List.of("state", "=", "active"))));
        if (!activeAssignments.isEmpty())
            throw new IllegalStateException("unit has active assignments");
        return env.inTransaction(() -> {
            env.write(HrDefs.ORG_UNIT, List.of(unitId), Map.of("active", false));
            return true;
        });
    }

    /** Reactivates an archived unit only when its parent is active. */
    public static boolean activateUnit(Env env, int unitId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> unit = load(env, HrDefs.ORG_UNIT, unitId);
        if (active(unit)) return true;
        int parentId = intOf(unit.get("parent_id"), 0);
        if (parentId > 0) {
            Map<String, Object> parent = load(env, HrDefs.ORG_UNIT, parentId);
            if (!active(parent))
                throw new IllegalStateException("parent unit is not active");
        }
        return env.inTransaction(() -> {
            env.write(HrDefs.ORG_UNIT, List.of(unitId), Map.of("active", true));
            return true;
        });
    }

    /** Hires an employee into an active unit and opens the initial active assignment. */
    public static int hire(Env env, Map<String, Object> employeeVals, int unitId,
                           String role, String reason) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (employeeVals == null)
            throw new IllegalArgumentException("employee values are required");
        Map<String, Object> unit = load(env, HrDefs.ORG_UNIT, unitId);
        if (!active(unit))
            throw new IllegalStateException("cannot hire into an inactive unit");
        String name = trimmed(employeeVals.get("name"));
        String employeeNo = trimmed(employeeVals.get("employee_no"));
        if (name == null || name.isEmpty())
            throw new IllegalArgumentException("employee name is required");
        if (employeeNo == null || employeeNo.isEmpty())
            throw new IllegalArgumentException("employee number is required");
        List<Integer> duplicate = env.search(HrDefs.EMPLOYEE, Query.of().activeTest(false)
                .domain(List.of(List.of("employee_no", "=", employeeNo))));
        if (!duplicate.isEmpty())
            throw new IllegalArgumentException("employee number already exists: " + employeeNo);
        int userId = intOf(employeeVals.get("user_id"), 0);
        if (userId > 0) {
            load(env, "res.users", userId);
            List<Integer> linked = env.search(HrDefs.EMPLOYEE, Query.of().activeTest(false)
                    .domain(List.of(List.of("user_id", "=", userId),
                            List.of("active", "=", true))));
            if (!linked.isEmpty())
                throw new IllegalStateException("user is already linked to an active employee");
        }
        String actualRole = normalizeRole(role, "member");
        String cleanReason = cleanReason(reason);
        String today = LocalDate.now().toString();
        return env.inTransaction(() -> {
            Map<String, Object> vals = new LinkedHashMap<>(employeeVals);
            vals.put("name", name);
            vals.put("employee_no", employeeNo);
            vals.put("unit_id", unitId);
            vals.put("active", true);
            int employeeId = env.create(HrDefs.EMPLOYEE, vals);
            Map<String, Object> assignment = new LinkedHashMap<>();
            assignment.put("employee_id", employeeId);
            assignment.put("unit_id", unitId);
            assignment.put("role", actualRole);
            assignment.put("state", "active");
            assignment.put("started_on", today);
            if (cleanReason != null) assignment.put("reason", cleanReason);
            env.create(HrDefs.ASSIGNMENT, assignment);
            return employeeId;
        });
    }

    /** Transfers an active employee, closing the previous assignment and opening a new one. */
    public static int transfer(Env env, int employeeId, int targetUnitId, String role,
                               String reason) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> employee = load(env, HrDefs.EMPLOYEE, employeeId);
        if (!active(employee))
            throw new IllegalStateException("inactive employee cannot be transferred");
        Map<String, Object> target = load(env, HrDefs.ORG_UNIT, targetUnitId);
        if (!active(target))
            throw new IllegalStateException("cannot transfer into an inactive unit");
        List<Integer> activeIds = env.search(HrDefs.ASSIGNMENT, Query.of()
                .domain(List.of(List.of("employee_id", "=", employeeId),
                        List.of("state", "=", "active"))));
        if (activeIds.isEmpty())
            throw new IllegalStateException("employee has no active assignment");
        int currentAssignmentId = activeIds.get(0);
        Map<String, Object> current = load(env, HrDefs.ASSIGNMENT, currentAssignmentId);
        int currentUnit = intOf(current.get("unit_id"), 0);
        if (currentUnit == targetUnitId)
            throw new IllegalArgumentException("employee is already assigned to this unit");
        String previousRole = str(current.get("role"));
        String actualRole = normalizeRole(role,
                previousRole.isBlank() ? "member" : previousRole);
        String cleanReason = cleanReason(reason);
        String today = LocalDate.now().toString();
        return env.inTransaction(() -> {
            Map<String, Object> ended = new LinkedHashMap<>();
            ended.put("state", "ended");
            ended.put("ended_on", today);
            if (cleanReason != null) ended.put("reason", cleanReason);
            env.write(HrDefs.ASSIGNMENT, List.of(currentAssignmentId), ended);
            env.write(HrDefs.EMPLOYEE, List.of(employeeId),
                    Map.of("unit_id", targetUnitId));
            Map<String, Object> next = new LinkedHashMap<>();
            next.put("employee_id", employeeId);
            next.put("unit_id", targetUnitId);
            next.put("role", actualRole);
            next.put("state", "active");
            next.put("started_on", today);
            return env.create(HrDefs.ASSIGNMENT, next);
        });
    }

    /** Ends one active assignment and clears the employee's current unit when it matched. */
    public static boolean endAssignment(Env env, int assignmentId, String reason) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> assignment = load(env, HrDefs.ASSIGNMENT, assignmentId);
        if (!"active".equals(str(assignment.get("state"))))
            throw new IllegalStateException("assignment is already ended");
        String cleanReason = cleanReason(reason);
        String today = LocalDate.now().toString();
        return env.inTransaction(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("state", "ended");
            patch.put("ended_on", today);
            if (cleanReason != null) patch.put("reason", cleanReason);
            env.write(HrDefs.ASSIGNMENT, List.of(assignmentId), patch);
            int employeeId = intOf(assignment.get("employee_id"), 0);
            int assignmentUnit = intOf(assignment.get("unit_id"), 0);
            if (employeeId > 0 && assignmentUnit > 0) {
                Map<String, Object> employee = load(env, HrDefs.EMPLOYEE, employeeId);
                if (intOf(employee.get("unit_id"), 0) == assignmentUnit) {
                    Map<String, Object> clear = new LinkedHashMap<>();
                    clear.put("unit_id", null);
                    env.write(HrDefs.EMPLOYEE, List.of(employeeId), clear);
                }
            }
            return true;
        });
    }

    /** Archives an employee and closes every active assignment. */
    public static boolean archiveEmployee(Env env, int employeeId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> employee = load(env, HrDefs.EMPLOYEE, employeeId);
        if (!active(employee)) return true;
        String today = LocalDate.now().toString();
        return env.inTransaction(() -> {
            List<Integer> activeIds = env.search(HrDefs.ASSIGNMENT, Query.of()
                    .domain(List.of(List.of("employee_id", "=", employeeId),
                            List.of("state", "=", "active"))));
            for (int assignmentId : activeIds) {
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("state", "ended");
                patch.put("ended_on", today);
                patch.put("reason", "archived");
                env.write(HrDefs.ASSIGNMENT, List.of(assignmentId), patch);
            }
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("active", false);
            patch.put("unit_id", null);
            env.write(HrDefs.EMPLOYEE, List.of(employeeId), patch);
            return true;
        });
    }

    /** Appoints an active unit member (direct or descendant) as the unit manager. */
    public static boolean setUnitManager(Env env, int unitId, int employeeId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Map<String, Object> unit = load(env, HrDefs.ORG_UNIT, unitId);
        if (!active(unit))
            throw new IllegalStateException("archived unit cannot appoint a manager");
        Map<String, Object> employee = load(env, HrDefs.EMPLOYEE, employeeId);
        if (!active(employee))
            throw new IllegalStateException("inactive employee cannot be unit manager");
        int assignmentId = activeAssignmentId(env, employeeId);
        if (assignmentId <= 0)
            throw new IllegalStateException("employee has no active assignment");
        Map<String, Object> assignment = load(env, HrDefs.ASSIGNMENT, assignmentId);
        int employeeUnit = intOf(assignment.get("unit_id"), 0);
        if (employeeUnit <= 0 || !isAncestorOrSelf(env, unitId, employeeUnit))
            throw new IllegalArgumentException(
                    "manager must belong to the unit or its descendants");
        return env.inTransaction(() -> {
            env.write(HrDefs.ORG_UNIT, List.of(unitId),
                    Map.of("manager_id", employeeId));
            return true;
        });
    }

    /** Returns unit names from the root down to the requested unit. */
    public static List<String> unitPath(Env env, int unitId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        List<String> names = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        int current = unitId;
        while (current > 0) {
            if (!seen.add(current))
                throw new IllegalStateException("unit hierarchy contains a cycle");
            if (seen.size() > MAX_DEPTH)
                throw new IllegalStateException("unit hierarchy is too deep");
            Map<String, Object> row = load(env, HrDefs.ORG_UNIT, current);
            names.add(0, str(row.get("name")));
            current = intOf(row.get("parent_id"), 0);
        }
        return List.copyOf(names);
    }

    /** Returns the unit and all of its descendants in breadth-first order. */
    public static List<Integer> descendantUnitIds(Env env, int unitId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        load(env, HrDefs.ORG_UNIT, unitId);
        List<Map<String, Object>> rows = env.searchRead(HrDefs.ORG_UNIT,
                Query.of().activeTest(false), List.of("parent_id"));
        Map<Integer, List<Integer>> children = new HashMap<>();
        for (Map<String, Object> row : rows) {
            int id = intOf(row.get("id"), 0);
            int parent = intOf(row.get("parent_id"), 0);
            if (id > 0) children.computeIfAbsent(parent, k -> new ArrayList<>()).add(id);
        }
        List<Integer> out = new ArrayList<>();
        Set<Integer> seen = new LinkedHashSet<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(unitId);
        while (!queue.isEmpty()) {
            int current = queue.removeFirst();
            if (!seen.add(current)) continue;
            out.add(current);
            for (int child : children.getOrDefault(current, List.of()))
                if (!seen.contains(child)) queue.addLast(child);
        }
        return List.copyOf(out);
    }

    /** Returns the id of the employee's active assignment, or 0 when none exists. */
    public static int activeAssignmentId(Env env, int employeeId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        List<Integer> ids = env.search(HrDefs.ASSIGNMENT, Query.of()
                .domain(List.of(List.of("employee_id", "=", employeeId),
                        List.of("state", "=", "active"))));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    /** Counts distinct active-assigned employees in the unit and its descendants. */
    public static int headcount(Env env, int unitId) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        Set<Integer> units = new LinkedHashSet<>(descendantUnitIds(env, unitId));
        List<Map<String, Object>> assignments = env.searchRead(HrDefs.ASSIGNMENT,
                Query.of().domain(List.of(List.of("state", "=", "active"))),
                List.of("employee_id", "unit_id"));
        Set<Integer> employees = new LinkedHashSet<>();
        for (Map<String, Object> row : assignments) {
            int assignedUnit = intOf(row.get("unit_id"), 0);
            int employeeId = intOf(row.get("employee_id"), 0);
            if (assignedUnit > 0 && units.contains(assignedUnit) && employeeId > 0)
                employees.add(employeeId);
        }
        return employees.size();
    }

    private static boolean isAncestorOrSelf(Env env, int ancestorId, int descendantId)
            throws Exception {
        int current = descendantId;
        Set<Integer> seen = new LinkedHashSet<>();
        while (current > 0 && seen.add(current) && seen.size() <= MAX_DEPTH) {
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

    private static Map<String, Object> load(Env env, String model, int id) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (id <= 0) throw new IllegalArgumentException("unknown " + model + ": #" + id);
        List<Map<String, Object>> rows = env.searchRead(model,
                Query.of().activeTest(false)
                        .domain(List.of(List.of("id", "=", id))).limit(1),
                List.of());
        if (rows.isEmpty())
            throw new IllegalArgumentException("unknown " + model + ": #" + id);
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        row.putIfAbsent("id", id);
        return row;
    }

    private static String normalizeRole(String role, String fallback) {
        String actual = role == null || role.isBlank() ? fallback : role.trim();
        if (!ROLES.contains(actual))
            throw new IllegalArgumentException("unsupported organization role: " + actual);
        return actual;
    }

    private static String cleanReason(String reason) {
        if (reason == null) return null;
        String clean = reason.trim();
        if (clean.length() > MAX_REASON_LENGTH)
            throw new IllegalArgumentException("reason is too long");
        return clean.isEmpty() ? null : clean;
    }

    private static boolean active(Map<String, Object> row) {
        Object value = row.get("active");
        if (value == null) return true;
        return jodoo.core.expr.Values.bool(value);
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number n) return n.intValue();
        if (value == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String trimmed(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
