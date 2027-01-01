package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.res.ResourceCalendarService;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic constraint solver for project task scheduling. Calendar rules
 * are delegated to {@link ResourceCalendarService}; numeric sums use
 * {@link DecimalMath}. Validation never writes; application writes one batch.
 */
public final class ProjectScheduleService {
    private static final int HORIZON_DAYS = 1095;
    private static final double EPS = 0.000001d;

    private ProjectScheduleService() {}

    /** Structured scheduling diagnostic surfaced through gantt_data and RPC. */
    public record Diagnostic(String code, List<Integer> taskIds, Integer resourceId, String message) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("code", code);
            out.put("task_ids", taskIds);
            if (resourceId != null) out.put("resource_id", resourceId);
            out.put("message", message);
            return out;
        }
    }

    /** Computed schedule node for one task. */
    public record TaskNode(int id, int durationDays, boolean milestone, String dateConstraint,
                           String constraintDate, String scheduleMode, String es, String ef,
                           String ls, String lf, int totalFloat, int freeFloat,
                           boolean critical, String state) {
        public String startDate() { return "alap".equals(scheduleMode) ? ls : es; }
        public String finishDate() { return "alap".equals(scheduleMode) ? lf : ef; }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("duration_days", durationDays);
            out.put("milestone", milestone);
            out.put("date_constraint", dateConstraint);
            out.put("constraint_date", constraintDate);
            out.put("schedule_mode", scheduleMode);
            out.put("es", es);
            out.put("ef", ef);
            out.put("ls", ls);
            out.put("lf", lf);
            out.put("date_start", startDate());
            out.put("date_end", finishDate());
            out.put("float_total_days", totalFloat);
            out.put("float_free_days", freeFloat);
            out.put("is_critical", critical);
            out.put("schedule_state", state);
            return out;
        }
    }

    /** Resource load for one working day. */
    public record ResourceLoad(int resourceId, String date, double allocatedHours,
                               double capacity, boolean conflict, List<Integer> taskIds) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("resource_id", resourceId);
            out.put("date", date);
            out.put("allocated_hours", DecimalMath.round(allocatedHours, 2));
            out.put("capacity", DecimalMath.round(capacity, 2));
            out.put("conflict", conflict);
            out.put("task_ids", taskIds);
            return out;
        }
    }

    /** Full dry-run result including diagnostics, critical path and resource load. */
    public record SchedulePlan(Map<Integer, TaskNode> nodes, List<Diagnostic> diagnostics,
                               List<ResourceLoad> resourceLoad, List<Integer> criticalPath,
                               String projectFinish, List<String> workingDays) {
        /** Hard date/calendar/dependency violations; resource overload is a policy input, not a date failure. */
        public boolean hardConstraintViolations() {
            for (Diagnostic d : diagnostics)
                if ("cycle".equals(d.code())
                        || "constraint_violation".equals(d.code())
                        || "environment_violation".equals(d.code())) return true;
            return false;
        }

        public Map<String, Object> toMap() {
            List<Map<String, Object>> tasks = new ArrayList<>();
            for (TaskNode node : nodes.values()) tasks.add(node.toMap());
            List<Map<String, Object>> diags = new ArrayList<>();
            for (Diagnostic d : diagnostics) diags.add(d.toMap());
            List<Map<String, Object>> loads = new ArrayList<>();
            for (ResourceLoad load : resourceLoad) loads.add(load.toMap());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tasks", tasks);
            out.put("diagnostics", diags);
            out.put("resource_load", loads);
            out.put("critical_path", criticalPath);
            out.put("project_finish", projectFinish);
            return out;
        }
    }

    private static final class Edge {
        final int from;
        final int to;
        final String relation;
        final String enforcement;
        final String origin;
        final int lag;

        Edge(int from, int to, String relation, String enforcement, String origin, int lag) {
            this.from = from;
            this.to = to;
            this.relation = relation;
            this.enforcement = enforcement;
            this.origin = origin;
            this.lag = lag;
        }

        boolean hard() { return "mandatory".equals(enforcement); }
    }

    private static final class MutableNode {
        final int id;
        final int duration;
        final boolean milestone;
        final String constraint;
        final String constraintDate;
        final String mode;
        final String dueDate;
        final int projectId;
        final int sequence;
        int es;
        int ef;
        int ls;
        int lf;
        int totalFloat;
        int freeFloat;
        boolean critical;
        String state = "scheduled";

        MutableNode(Map<String, Object> row) {
            this.id = (int) Values.num(row.get("id"));
            this.duration = row.get("duration_days") == null ? 1
                    : (int) Values.num(row.get("duration_days"));
            this.milestone = Boolean.TRUE.equals(row.get("milestone"));
            this.constraint = row.get("date_constraint") == null ? "none"
                    : String.valueOf(row.get("date_constraint"));
            this.constraintDate = str(row.get("constraint_date"));
            this.mode = row.get("schedule_mode") == null ? "asap"
                    : String.valueOf(row.get("schedule_mode"));
            this.dueDate = str(row.get("due_date"));
            this.projectId = row.get("project_id") == null ? 0
                    : (int) Values.num(row.get("project_id"));
            this.sequence = row.get("sequence") == null ? 10
                    : (int) Values.num(row.get("sequence"));
        }

        int effectiveDuration() {
            if (milestone) return 0;
            return Math.max(1, duration);
        }
    }

    /** Computes a schedule plan from caller-supplied rows without any environment queries. */
    public static SchedulePlan compute(List<Map<String, Object>> taskRows,
                                       List<Map<String, Object>> dependencyRows,
                                       List<Map<String, Object>> assignmentRows,
                                       List<Map<String, Object>> availabilityRows,
                                       List<Map<String, Object>> environmentRows,
                                       Map<Integer, Map<String, Object>> projects,
                                       Map<Integer, Double> resourceCapacities,
                                       List<String> workingDays,
                                       String defaultCalendarStart,
                                       String projectDeadline) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<Integer, MutableNode> nodes = new LinkedHashMap<>();
        for (Map<String, Object> row : taskRows) {
            if (Boolean.FALSE.equals(row.get("active"))) continue;
            MutableNode node = new MutableNode(row);
            nodes.put(node.id, node);
        }
        List<Edge> edges = readEdges(dependencyRows, nodes, diagnostics);
        List<Integer> order = topological(nodes, edges);
        if (order == null) {
            diagnostics.add(new Diagnostic("cycle", List.copyOf(nodes.keySet()), null,
                    "mandatory dependency cycle detected"));
            for (MutableNode node : nodes.values()) node.state = "constraint_violation";
            return finish(workingDays, nodes, diagnostics, new ArrayList<>(), List.of(),
                    defaultCalendarStart, projectDeadline);
        }
        Map<Integer, List<String[]>> blackouts = blackouts(environmentRows);
        String startDay = horizonStart(nodes, projects, workingDays, defaultCalendarStart);
        List<String> days = workingDays(startDay, workingDays, projects);
        Map<String, Integer> indexOf = indexOf(days);

        forward(nodes, edges, order, indexOf, days, blackouts, projects,
                projectDeadline, diagnostics);
        backward(nodes, edges, order, indexOf, days, projects, projectDeadline);
        List<Integer> criticalPath = order.stream().filter(id -> nodes.get(id).critical).toList();
        List<ResourceLoad> loads = resourceLoad(nodes, assignmentRows, availabilityRows,
                resourceCapacities, days, indexOf, diagnostics);
        return finish(days, nodes, diagnostics, loads, criticalPath,
                defaultCalendarStart, projectDeadline);
    }

    /** Resolves the ordered working-day calendar through ResourceCalendarService. */
    public static List<String> workingDaysForCalendar(Env env, Integer calendarId)
            throws Exception {
        int cal = calendarId != null && calendarId > 0 ? calendarId : firstCalendar(env);
        if (cal <= 0) return List.of();
        LocalDate start = LocalDate.now().minusDays(365);
        LocalDateTime from = start.atStartOfDay();
        LocalDateTime to = start.plusDays(HORIZON_DAYS + 730).atStartOfDay();
        ZoneId zone = ResourceCalendarService.validateTimezone(
                String.valueOf(ResourceCalendarService.calendar(env, cal).getOrDefault("tz", "UTC")));
        Set<LocalDate> days = new LinkedHashSet<>();
        for (ResourceCalendarService.Interval iv :
                ResourceCalendarService.workingIntervals(env, cal, from, to, null)) {
            LocalDate first = iv.start().atZone(zone).toLocalDate();
            LocalDate last = iv.end().minusNanos(1).atZone(zone).toLocalDate();
            for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) days.add(d);
        }
        List<String> out = new ArrayList<>();
        for (LocalDate d : days) out.add(d.toString());
        return out;
    }

    private static int firstCalendar(Env env) {
        List<Integer> calendars = env.search("resource.calendar", List.of());
        return calendars.isEmpty() ? 0 : calendars.get(0);
    }

    private static List<Edge> readEdges(List<Map<String, Object>> rows,
                                        Map<Integer, MutableNode> nodes,
                                        List<Diagnostic> diagnostics) {
        List<Edge> edges = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (Boolean.FALSE.equals(row.get("active"))) continue;
            int from = (int) Values.num(row.get("predecessor_id"));
            int to = (int) Values.num(row.get("successor_id"));
            if (!nodes.containsKey(from) || !nodes.containsKey(to)) continue;
            String enforcement = strOrDefault(row.get("enforcement"), "mandatory");
            String origin = strOrDefault(row.get("origin"), "internal");
            String relation = strOrDefault(row.get("relation_type"), "FS");
            int lag = row.get("lag_days") == null ? 0 : (int) Values.num(row.get("lag_days"));
            edges.add(new Edge(from, to, relation, enforcement, origin, lag));
            if ("external".equals(origin) && "mandatory".equals(enforcement))
                diagnostics.add(new Diagnostic("external_dependency", List.of(from, to), null,
                        "external mandatory dependency requires team-controlled successor adjustment"));
        }
        return edges;
    }

    private static List<Integer> topological(Map<Integer, MutableNode> nodes, List<Edge> edges) {
        Map<Integer, Integer> indegree = new HashMap<>();
        Map<Integer, List<Edge>> out = new HashMap<>();
        for (int id : nodes.keySet()) {
            indegree.put(id, 0);
            out.put(id, new ArrayList<>());
        }
        for (Edge e : edges) {
            if (!e.hard()) continue;
            out.get(e.from).add(e);
            indegree.put(e.to, indegree.get(e.to) + 1);
        }
        List<Integer> queue = new ArrayList<>();
        for (int id : nodes.keySet()) if (indegree.get(id) == 0) queue.add(id);
        List<Integer> order = new ArrayList<>();
        while (!queue.isEmpty()) {
            int id = queue.remove(0);
            order.add(id);
            for (Edge e : out.get(id)) {
                int next = indegree.get(e.to) - 1;
                indegree.put(e.to, next);
                if (next == 0) queue.add(e.to);
            }
        }
        return order.size() == nodes.size() ? order : null;
    }

    private static void forward(Map<Integer, MutableNode> nodes, List<Edge> edges,
                                List<Integer> order, Map<String, Integer> indexOf,
                                List<String> days, Map<Integer, List<String[]>> blackouts,
                                Map<Integer, Map<String, Object>> projects,
                                String projectDeadline, List<Diagnostic> diagnostics) {
        Map<Integer, List<Edge>> incoming = new HashMap<>();
        for (int id : nodes.keySet()) incoming.put(id, new ArrayList<>());
        for (Edge e : edges) incoming.get(e.to).add(e);
        int max = days.size() - 1;
        for (int id : order) {
            MutableNode node = nodes.get(id);
            int duration = node.effectiveDuration();
            int es = 0;
            List<String> conflicts = new ArrayList<>();
            List<String> environmentConflicts = new ArrayList<>();
            int startIdx = lowerBound(indexOf, node.constraintDate);
            if (startIdx >= 0) {
                if ("must_start_on".equals(node.constraint)
                        || "start_no_earlier_than".equals(node.constraint)) es = Math.max(es, startIdx);
                else if ("finish_no_earlier_than".equals(node.constraint))
                    es = Math.max(es, startIdx - duration + 1);
            }
            for (Edge e : incoming.get(id)) {
                if (!e.hard()) continue;
                MutableNode pred = nodes.get(e.from);
                int bound = predecessorBound(e, pred.es, pred.ef, duration);
                if (bound > es) es = bound;
            }
            int ef = es + duration - 1;
            int upper = max;
            int deadlineIdx = lowerBound(indexOf, projectDeadline);
            if (deadlineIdx >= 0) upper = Math.min(upper, deadlineIdx);
            Map<String, Object> project = projects.get(node.projectId);
            if (project != null && project.get("deadline") != null) {
                int pIdx = lowerBound(indexOf, str(project.get("deadline")));
                if (pIdx >= 0) upper = Math.min(upper, pIdx);
            }
            if (startIdx >= 0) {
                if ("must_start_on".equals(node.constraint)) {
                    // Exact start is enforced below once es is finalised.
                } else if ("start_no_later_than".equals(node.constraint))
                    upper = Math.min(upper, Math.min(max, startIdx + duration - 1));
                else if ("must_finish_on".equals(node.constraint)
                        || "finish_no_later_than".equals(node.constraint))
                    upper = Math.min(upper, startIdx);
                else if ("finish_no_earlier_than".equals(node.constraint))
                    es = Math.max(es, startIdx - duration + 1);
                else if ("start_no_earlier_than".equals(node.constraint))
                    es = Math.max(es, startIdx);
            }
            if (node.dueDate != null && "none".equals(node.constraint)) {
                int dueIdx = lowerBound(indexOf, node.dueDate);
                if (dueIdx >= 0) upper = Math.min(upper, dueIdx);
            }
            es = Math.max(0, Math.min(es, max));
            ef = Math.min(es + duration - 1, max);
            if ("must_start_on".equals(node.constraint) && startIdx >= 0
                    && es != startIdx) conflicts.add("must_start_on " + node.constraintDate);
            if (ef > upper) conflicts.add("finish or start bound " + days.get(Math.min(upper, max)));
            for (int i = Math.max(0, es); i <= Math.min(ef, days.size() - 1); i++) {
                String day = days.get(i);
                for (String[] window : blackouts.getOrDefault(node.projectId, List.of()))
                    if (day.compareTo(window[0]) >= 0 && day.compareTo(window[1]) <= 0) {
                        conflicts.add("environment blackout " + window[0] + ".." + window[1]);
                        environmentConflicts.add("environment blackout " + window[0] + ".." + window[1]);
                        break;
                    }
                if (!environmentConflicts.isEmpty()) break;
            }
            if (!environmentConflicts.isEmpty()) {
                node.state = "constraint_violation";
                diagnostics.add(new Diagnostic("environment_violation", List.of(id), null,
                        "task " + id + " violates " + String.join("; ", environmentConflicts)));
            }
            if (!conflicts.isEmpty()) {
                node.state = "constraint_violation";
                diagnostics.add(new Diagnostic("constraint_violation", List.of(id), null,
                        "task " + id + " violates " + String.join("; ", conflicts)));
            }
            node.es = es;
            node.ef = ef;
        }
        // Soft edges are evaluated after every node has its earliest dates: a
        // discretionary predecessor may appear later in topological order.
        for (int id : order) {
            MutableNode node = nodes.get(id);
            int duration = node.effectiveDuration();
            for (Edge e : incoming.get(id)) {
                if (e.hard()) continue;
                MutableNode pred = nodes.get(e.from);
                if (node.es < predecessorBound(e, pred.es, pred.ef, duration))
                    diagnostics.add(new Diagnostic("discretionary_dependency",
                            List.of(e.from, e.to), null,
                            "discretionary " + e.relation + " dependency violated"));
            }
        }
    }

    private static void backward(Map<Integer, MutableNode> nodes, List<Edge> edges,
                                 List<Integer> order, Map<String, Integer> indexOf,
                                 List<String> days,
                                 Map<Integer, Map<String, Object>> projects,
                                 String projectDeadline) {
        Map<Integer, List<Edge>> outgoing = new HashMap<>();
        for (int id : nodes.keySet()) outgoing.put(id, new ArrayList<>());
        for (Edge e : edges) outgoing.get(e.from).add(e);
        int max = days.size() - 1;
        int ceiling = 0;
        for (MutableNode node : nodes.values()) ceiling = Math.max(ceiling, node.ef);
        int deadlineIdx = lowerBound(indexOf, projectDeadline);
        if (deadlineIdx >= 0) ceiling = Math.min(ceiling, deadlineIdx);
        for (Map<String, Object> project : projects.values()) {
            if (project.get("deadline") != null) {
                int idx = lowerBound(indexOf, str(project.get("deadline")));
                if (idx >= 0) ceiling = Math.min(ceiling, idx);
            }
        }
        ceiling = Math.min(ceiling, max);
        for (int i = order.size() - 1; i >= 0; i--) {
            MutableNode node = nodes.get(order.get(i));
            int duration = node.effectiveDuration();
            int lf = ceiling;
            int startIdx = lowerBound(indexOf, node.constraintDate);
            if (startIdx >= 0) {
                switch (node.constraint) {
                    case "must_finish_on", "finish_no_later_than" ->
                            lf = Math.min(lf, startIdx);
                    case "must_start_on" ->
                            lf = Math.min(lf, Math.min(ceiling, startIdx + duration - 1));
                    case "start_no_later_than" ->
                            lf = Math.min(lf, Math.min(ceiling, startIdx + duration - 1));
                    case "start_no_earlier_than" ->
                            lf = Math.max(lf, Math.min(ceiling, startIdx + duration - 1));
                    default -> { }
                }
            }
            int dueIdx = lowerBound(indexOf, node.dueDate);
            if (dueIdx >= 0 && "none".equals(node.constraint)) lf = Math.min(lf, dueIdx);
            for (Edge e : outgoing.get(node.id)) {
                if (!e.hard()) continue;
                MutableNode succ = nodes.get(e.to);
                lf = Math.min(lf, successorBound(e, succ.ls, succ.lf, duration));
            }
            lf = Math.max(0, Math.min(lf, ceiling));
            node.lf = lf;
            node.ls = Math.max(0, lf - duration + 1);
            node.totalFloat = node.ls - node.es;
            node.critical = node.totalFloat <= 0;
            int free = Integer.MAX_VALUE;
            for (Edge e : outgoing.get(node.id)) {
                if (!e.hard()) continue;
                MutableNode succ = nodes.get(e.to);
                int slack = switch (e.relation) {
                    case "SS" -> succ.es - node.es - e.lag;
                    case "FF" -> succ.ef - node.ef - e.lag;
                    case "SF" -> succ.ef - node.es - e.lag;
                    default -> succ.es - node.ef - 1 - e.lag;
                };
                free = Math.min(free, slack);
            }
            node.freeFloat = free == Integer.MAX_VALUE ? 0 : Math.max(0, free);
        }
    }

    private static int predecessorBound(Edge e, int predEs, int predEf, int succDuration) {
        return switch (e.relation) {
            case "SS" -> predEs + e.lag;
            case "FF" -> predEf + e.lag - succDuration + 1;
            case "SF" -> predEs + e.lag - succDuration + 1;
            default -> predEf + 1 + e.lag;
        };
    }

    private static int successorBound(Edge e, int succLs, int succLf, int predDuration) {
        return switch (e.relation) {
            case "SS" -> Math.min(Integer.MAX_VALUE, succLs - e.lag + predDuration - 1);
            case "FF" -> succLf - e.lag;
            case "SF" -> Math.min(Integer.MAX_VALUE, succLf - e.lag + predDuration - 1);
            default -> succLs - 1 - e.lag;
        };
    }

    private static List<ResourceLoad> resourceLoad(Map<Integer, MutableNode> nodes,
                                                   List<Map<String, Object>> assignments,
                                                   List<Map<String, Object>> availability,
                                                   Map<Integer, Double> resourceCapacities,
                                                   List<String> days,
                                                   Map<String, Integer> indexOf,
                                                   List<Diagnostic> diagnostics) {
        Map<Integer, List<Map<String, Object>>> byResource = new LinkedHashMap<>();
        for (Map<String, Object> a : assignments) {
            if (a.get("resource_id") == null) continue;
            int rid = (int) Values.num(a.get("resource_id"));
            byResource.computeIfAbsent(rid, k -> new ArrayList<>()).add(a);
        }
        List<ResourceLoad> loads = new ArrayList<>();
        for (Map.Entry<Integer, List<Map<String, Object>>> entry : byResource.entrySet()) {
            int rid = entry.getKey();
            double fallback = resourceCapacities.getOrDefault(rid, 8.0d);
            for (int i = 0; i < days.size(); i++) {
                String day = days.get(i);
                double capacity = effectiveCapacity(rid, day, fallback, availability);
                double allocated = 0;
                List<Integer> taskIds = new ArrayList<>();
                for (Map<String, Object> a : entry.getValue()) {
                    int taskId = (int) Values.num(a.get("task_id"));
                    MutableNode node = nodes.get(taskId);
                    if (node == null) continue;
                    int from = Math.max(node.es, lowerBound(indexOf, str(a.get("date_start"))));
                    int to = Math.min(node.ef, lowerBound(indexOf, str(a.get("date_end"))));
                    if (from < 0) from = node.es;
                    if (to < 0) to = node.ef;
                    int span = Math.max(1, to - from + 1);
                    if (i < from || i > to) continue;
                    double hours = DecimalMath.divide(Values.num(a.get("hours")), span);
                    allocated = DecimalMath.add(allocated, hours);
                    taskIds.add(taskId);
                }
                boolean hasWindow = hasAvailability(rid, day, availability);
                if (allocated <= EPS && taskIds.isEmpty() && !hasWindow) continue;
                boolean conflict = DecimalMath.round(allocated, 6) > DecimalMath.round(capacity, 6);
                if (conflict) {
                    diagnostics.add(new Diagnostic("resource_conflict", taskIds, rid,
                            "resource " + rid + " overloaded on " + day + ": "
                                    + DecimalMath.round(allocated, 2) + " > "
                                    + DecimalMath.round(capacity, 2)));
                    for (int taskId : taskIds) nodes.get(taskId).state = "resource_conflict";
                }
                loads.add(new ResourceLoad(rid, day, allocated, capacity, conflict, taskIds));
            }
        }
        return loads;
    }

    private static boolean hasAvailability(int resourceId, String day,
                                           List<Map<String, Object>> availability) {
        for (Map<String, Object> row : availability) {
            if (Boolean.FALSE.equals(row.get("active"))) continue;
            if (row.get("resource_id") == null
                    || (int) Values.num(row.get("resource_id")) != resourceId) continue;
            String from = str(row.get("date_start"));
            String to = str(row.get("date_end"));
            if (from != null && to != null && day.compareTo(from) >= 0 && day.compareTo(to) <= 0)
                return true;
        }
        return false;
    }

    private static double effectiveCapacity(int resourceId, String day, double fallback,
                                            List<Map<String, Object>> availability) {
        Double best = null;
        int bestSpan = Integer.MAX_VALUE;
        for (Map<String, Object> row : availability) {
            if (Boolean.FALSE.equals(row.get("active"))) continue;
            if (row.get("resource_id") == null) continue;
            if ((int) Values.num(row.get("resource_id")) != resourceId) continue;
            String from = str(row.get("date_start"));
            String to = str(row.get("date_end"));
            if (from == null || to == null || day.compareTo(from) < 0 || day.compareTo(to) > 0)
                continue;
            int span = (int) (LocalDate.parse(to).toEpochDay() - LocalDate.parse(from).toEpochDay()) + 1;
            if (span >= bestSpan) continue;
            bestSpan = span;
            best = "unavailable".equals(row.get("availability")) ? 0.0d
                    : (row.get("capacity_override") == null ? fallback
                            : Values.num(row.get("capacity_override")));
        }
        return best == null ? fallback : best;
    }

    private static Map<Integer, List<String[]>> blackouts(List<Map<String, Object>> rows) {
        Map<Integer, List<String[]>> out = new HashMap<>();
        for (Map<String, Object> row : rows) {
            if (Boolean.FALSE.equals(row.get("active"))) continue;
            String from = str(row.get("date_start"));
            String to = str(row.get("date_end"));
            if (from == null || to == null) continue;
            int projectId = row.get("project_id") == null ? 0
                    : (int) Values.num(row.get("project_id"));
            out.computeIfAbsent(projectId, k -> new ArrayList<>()).add(new String[] { from, to });
        }
        return out;
    }

    private static String horizonStart(Map<Integer, MutableNode> nodes,
                                       Map<Integer, Map<String, Object>> projects,
                                       List<String> workingDays, String fallback) {
        String earliest = fallback;
        for (MutableNode node : nodes.values()) {
            for (String candidate : new String[] { node.constraintDate, node.dueDate })
                if (candidate != null && (earliest == null || candidate.compareTo(earliest) < 0))
                    earliest = candidate;
        }
        for (Map<String, Object> project : projects.values()) {
            String start = str(project.get("date_start"));
            if (start != null && (earliest == null || start.compareTo(earliest) < 0))
                earliest = start;
        }
        if (earliest == null) earliest = workingDays.isEmpty() ? LocalDate.now().toString()
                : workingDays.get(0);
        return earliest;
    }

    private static List<String> workingDays(String start, List<String> all,
                                            Map<Integer, Map<String, Object>> projects) {
        if (all.isEmpty()) return List.of();
        int from = lowerBound(all, start);
        if (from < 0) from = 0;
        int to = Math.min(all.size(), from + HORIZON_DAYS);
        for (Map<String, Object> p : projects.values()) {
            if (p.get("deadline") != null) {
                int idx = lowerBound(all, str(p.get("deadline")));
                if (idx >= from) to = Math.min(to, idx + 1);
            }
        }
        return all.subList(from, to);
    }

    private static int lowerBound(List<String> days, String day) {
        if (day == null || day.isEmpty()) return -1;
        int lo = 0;
        int hi = days.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (days.get(mid).compareTo(day) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo < days.size() ? lo : -1;
    }

    private static int lowerBound(Map<String, Integer> indexOf, String day) {
        if (day == null || day.isEmpty()) return -1;
        Integer index = indexOf.get(day);
        if (index != null) return index;
        int lo = 0;
        int hi = indexOf.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            String key = keyAt(indexOf, mid);
            if (key.compareTo(day) < 0) lo = mid + 1;
            else hi = mid;
        }
        return lo < indexOf.size() ? lo : -1;
    }

    private static String keyAt(Map<String, Integer> indexOf, int position) {
        for (Map.Entry<String, Integer> e : indexOf.entrySet())
            if (e.getValue() == position) return e.getKey();
        return "";
    }

    private static Map<String, Integer> indexOf(List<String> days) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < days.size(); i++) out.put(days.get(i), i);
        return out;
    }

    private static SchedulePlan finish(List<String> days, Map<Integer, MutableNode> nodes,
                                       List<Diagnostic> diagnostics, List<ResourceLoad> loads,
                                       List<Integer> criticalPath, String fallback,
                                       String projectDeadline) {
        Map<Integer, TaskNode> out = new LinkedHashMap<>();
        int maxEf = 0;
        for (Map.Entry<Integer, MutableNode> e : nodes.entrySet()) {
            MutableNode n = e.getValue();
            String es = at(days, "alap".equals(n.mode) ? n.ls : n.es, fallback);
            String ef = at(days, "alap".equals(n.mode) ? n.lf : n.ef, fallback);
            String ls = at(days, n.ls, fallback);
            String lf = at(days, n.lf, fallback);
            out.put(e.getKey(), new TaskNode(n.id, n.effectiveDuration(), n.milestone,
                    n.constraint, n.constraintDate, n.mode, es, ef, ls, lf,
                    n.totalFloat, n.freeFloat, n.critical, n.state));
            maxEf = Math.max(maxEf, n.ef);
        }
        String finishDate = at(days, maxEf, fallback);
        if (projectDeadline != null && finishDate != null
                && projectDeadline.compareTo(finishDate) < 0) finishDate = projectDeadline;
        return new SchedulePlan(out, diagnostics, loads, criticalPath, finishDate, days);
    }

    private static String at(List<String> days, int index, String fallback) {
        if (days.isEmpty()) return fallback;
        int i = Math.max(0, Math.min(index, days.size() - 1));
        return days.get(i);
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static String strOrDefault(Object raw, String fallback) {
        String text = str(raw);
        return text == null || text.isEmpty() ? fallback : text;
    }

    /** Immutable snapshot of all scheduling inputs loaded through the caller's Env. */
    private record Input(List<Map<String, Object>> tasks,
                         List<Map<String, Object>> dependencies,
                         List<Map<String, Object>> assignments,
                         List<Map<String, Object>> availability,
                         List<Map<String, Object>> environment,
                         Map<Integer, Map<String, Object>> projects,
                         Map<Integer, Double> resourceCapacities,
                         List<String> workingDays,
                         String calendarStart,
                         String projectDeadline) {
        SchedulePlan run() {
            return compute(tasks, dependencies, assignments, availability, environment,
                    projects, resourceCapacities, workingDays, calendarStart, projectDeadline);
        }

        Input withShift(int taskId, String date) {
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> row : tasks) {
                if (row.get("id") != null && (int) Values.num(row.get("id")) == taskId) {
                    Map<String, Object> copy = new LinkedHashMap<>(row);
                    copy.put("date_constraint", "start_no_earlier_than");
                    copy.put("constraint_date", date);
                    next.add(copy);
                } else next.add(row);
            }
            return new Input(next, dependencies, assignments, availability, environment,
                    projects, resourceCapacities, workingDays, calendarStart, projectDeadline);
        }
    }

    /** Loads all scheduling inputs through the caller's Env, enforcing ACLs. */
    private static Input load(Env env, List<Object> domain) throws Exception {
        List<Map<String, Object>> tasks = env.searchRead("project.task", Query.of().domain(domain),
                List.of("id", "name", "active", "date_start", "date_end", "duration_days",
                        "milestone", "date_constraint", "constraint_date", "schedule_mode",
                        "due_date", "project_id", "sequence"));
        List<Integer> taskIds = new ArrayList<>();
        Set<Integer> projectIds = new LinkedHashSet<>();
        for (Map<String, Object> t : tasks) {
            if (Boolean.FALSE.equals(t.get("active"))) continue;
            taskIds.add((int) Values.num(t.get("id")));
            if (t.get("project_id") != null)
                projectIds.add((int) Values.num(t.get("project_id")));
        }
        List<Map<String, Object>> dependencies = List.of();
        List<Map<String, Object>> assignments = List.of();
        if (!taskIds.isEmpty()) {
            dependencies = env.searchRead("project.task.dependency", Query.of().domain(List.of(
                    "&", "&", List.of("active", "=", true),
                    List.of("predecessor_id", "in", taskIds),
                    List.of("successor_id", "in", taskIds))),
                    List.of("id", "predecessor_id", "successor_id", "enforcement",
                            "origin", "relation_type", "lag_days", "active"));
            assignments = env.searchRead("project.assignment", Query.of().domain(List.of(
                    "&", List.of("state", "in", List.of("planned", "confirmed")),
                    List.of("task_id", "in", taskIds))),
                    List.of("id", "task_id", "resource_id", "hours", "date_start", "date_end"));
        }
        Map<Integer, Map<String, Object>> projects = new LinkedHashMap<>();
        List<Map<String, Object>> environment = List.of();
        if (!projectIds.isEmpty()) {
            for (Map<String, Object> p : env.searchRead("project.project",
                    Query.of().domain(List.of(List.of("id", "in", List.copyOf(projectIds)))),
                    List.of("id", "calendar_id", "deadline", "date_start", "date_end",
                            "resource_policy")))
                projects.put((int) Values.num(p.get("id")), p);
            environment = env.searchRead("project.environment.constraint", Query.of().domain(
                    List.of("&", List.of("active", "=", true),
                            List.of("project_id", "in", List.copyOf(projectIds)))),
                    List.of("id", "project_id", "date_start", "date_end", "kind", "active"));
        }
        Set<Integer> resourceIds = new LinkedHashSet<>();
        for (Map<String, Object> a : assignments)
            if (a.get("resource_id") != null)
                resourceIds.add((int) Values.num(a.get("resource_id")));
        for (Map<String, Object> p : projects.values())
            if (p.get("calendar_id") != null)
                resourceIds.add((int) Values.num(p.get("calendar_id")));
        List<Map<String, Object>> availability = List.of();
        Map<Integer, Double> capacities = new HashMap<>();
        if (!resourceIds.isEmpty()) {
            availability = env.searchRead("project.resource.availability",
                    Query.of().domain(List.of("&", List.of("active", "=", true),
                            List.of("resource_id", "in", List.copyOf(resourceIds)))),
                    List.of("id", "resource_id", "date_start", "date_end",
                            "availability", "capacity_override", "active"));
            for (Map<String, Object> r : env.searchRead("project.resource",
                    Query.of().domain(List.of(List.of("id", "in", List.copyOf(resourceIds)))),
                    List.of("id", "capacity", "calendar_id")))
                capacities.put((int) Values.num(r.get("id")),
                        r.get("capacity") == null ? 8.0d : Values.num(r.get("capacity")));
        }
        Integer calendarId = null;
        for (Map<String, Object> p : projects.values())
            if (p.get("calendar_id") != null) {
                calendarId = (int) Values.num(p.get("calendar_id"));
                break;
            }
        List<String> workingDays = workingDaysForCalendar(env, calendarId);
        String projectDeadline = null;
        for (Map<String, Object> p : projects.values()) {
            String deadline = str(p.get("deadline"));
            if (deadline != null && (projectDeadline == null || deadline.compareTo(projectDeadline) < 0))
                projectDeadline = deadline;
        }
        return new Input(tasks, dependencies, assignments, availability, environment,
                projects, capacities, workingDays, null, projectDeadline);
    }

    public static SchedulePlan loadAndCompute(Env env, List<Object> domain) throws Exception {
        return load(env, domain).run();
    }

    /** Writes computed dates, float, criticality and state in one transaction. */
    public static SchedulePlan apply(Env env, List<Object> domain) throws Exception {
        SchedulePlan plan = loadAndCompute(env, domain);
        if (plan.hardConstraintViolations()) return plan;
        writePlan(env, plan, List.of());
        return plan;
    }

    /** Resource leveling: shifts conflicting tasks forward, allowed to extend the finish date. */
    public static SchedulePlan level(Env env, int projectId) throws Exception {
        Input input = load(env, List.of(List.of("project_id", "=", projectId)));
        SchedulePlan plan = input.run();
        if (plan.hardConstraintViolations()) return plan;
        for (int step = 0; step < 20 && conflictCount(plan) > 0; step++) {
            ResourceLoad conflict = firstConflict(plan);
            int target = chooseTask(plan, conflict, false, input);
            if (target <= 0) break;
            String next = nextWorkingDay(input.workingDays(), plan.nodes().get(target).es());
            if (next == null) break;
            SchedulePlan candidate = input.withShift(target, next).run();
            if (candidate.hardConstraintViolations() || conflictCount(candidate) >= conflictCount(plan)) break;
            plan = candidate;
        }
        writePlan(env, plan, input.tasks());
        return plan;
    }

    /** Resource smoothing: shifts only positive-float tasks; critical path and finish stay fixed. */
    public static SchedulePlan smooth(Env env, int projectId) throws Exception {
        Input input = load(env, List.of(List.of("project_id", "=", projectId)));
        SchedulePlan baseline = input.run();
        if (baseline.hardConstraintViolations()) return baseline;
        SchedulePlan plan = baseline;
        for (int step = 0; step < 20 && conflictCount(plan) > 0; step++) {
            ResourceLoad conflict = firstConflict(plan);
            int target = chooseTask(plan, conflict, true, input);
            if (target <= 0) break;
            TaskNode node = plan.nodes().get(target);
            String next = nextWorkingDay(input.workingDays(), node.es());
            if (next == null || next.compareTo(node.ls()) > 0) break;
            SchedulePlan candidate = input.withShift(target, next).run();
            if (candidate.hardConstraintViolations()
                    || !candidate.criticalPath().equals(baseline.criticalPath())
                    || !java.util.Objects.equals(candidate.projectFinish(), baseline.projectFinish())
                    || conflictCount(candidate) >= conflictCount(plan)) break;
            plan = candidate;
        }
        if (conflictCount(plan) >= conflictCount(baseline) && conflictCount(baseline) > 0)
            return baseline;
        writePlan(env, plan, input.tasks());
        return plan;
    }

    private static void writePlan(Env env, SchedulePlan plan,
                                  List<Map<String, Object>> constraintRows) throws Exception {
        Map<Integer, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> row : constraintRows)
            if (row.get("id") != null) byId.put((int) Values.num(row.get("id")), row);
        for (TaskNode node : plan.nodes().values()) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("date_start", node.startDate());
            vals.put("date_end", node.finishDate());
            vals.put("duration_days", node.durationDays());
            vals.put("float_total_days", node.totalFloat());
            vals.put("float_free_days", node.freeFloat());
            vals.put("is_critical", node.critical());
            vals.put("schedule_state", "scheduled");
            Map<String, Object> source = byId.get(node.id());
            if (source != null) {
                vals.put("date_constraint", strOrDefault(source.get("date_constraint"), "none"));
                vals.put("constraint_date", str(source.get("constraint_date")));
            }
            env.write("project.task", List.of(node.id()), vals);
        }
    }

    private static long conflictCount(SchedulePlan plan) {
        return plan.resourceLoad().stream().filter(ResourceLoad::conflict).count();
    }

    private static ResourceLoad firstConflict(SchedulePlan plan) {
        return plan.resourceLoad().stream().filter(ResourceLoad::conflict)
                .min(Comparator.comparing(ResourceLoad::date)
                        .thenComparingInt(ResourceLoad::resourceId))
                .orElse(null);
    }

    private static int chooseTask(SchedulePlan plan, ResourceLoad conflict,
                                  boolean positiveFloatOnly, Input input) {
        if (conflict == null) return 0;
        Map<Integer, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> row : input.tasks())
            if (row.get("id") != null) rows.put((int) Values.num(row.get("id")), row);
        int best = 0;
        int bestFloat = Integer.MIN_VALUE;
        int bestSeq = Integer.MAX_VALUE;
        for (int taskId : conflict.taskIds()) {
            TaskNode node = plan.nodes().get(taskId);
            if (node == null || node.milestone()) continue;
            if (positiveFloatOnly && node.totalFloat() <= 0) continue;
            Map<String, Object> row = rows.get(taskId);
            int seq = row == null || row.get("sequence") == null ? 10
                    : (int) Values.num(row.get("sequence"));
            if (node.totalFloat() > bestFloat
                    || (node.totalFloat() == bestFloat && (seq < bestSeq
                    || (seq == bestSeq && taskId < best)))) {
                best = taskId;
                bestFloat = node.totalFloat();
                bestSeq = seq;
            }
        }
        return best;
    }

    private static String nextWorkingDay(List<String> days, String date) {
        for (String day : days) if (date == null || day.compareTo(date) > 0) return day;
        return null;
    }

    /** Rejects a direct task date edit that violates any hard date or environmental bound. */
    public static void validateTaskEdit(Env env, int taskId, Map<String, Object> vals)
            throws Exception {
        List<Map<String, Object>> rows = env.read("project.task", List.of(taskId),
                List.of("project_id", "date_start", "date_end", "duration_days", "milestone",
                        "date_constraint", "constraint_date", "due_date"));
        if (rows.isEmpty()) return;
        Map<String, Object> row = new LinkedHashMap<>(rows.get(0));
        row.putAll(vals);
        String start = str(row.get("date_start"));
        String end = str(row.get("date_end"));
        if (start != null && end != null && end.compareTo(start) < 0)
            throw new IllegalArgumentException("date_end cannot be before date_start");
        String constraint = strOrDefault(row.get("date_constraint"), "none");
        String bound = str(row.get("constraint_date"));
        if (bound != null && (start != null || end != null)) {
            switch (constraint) {
                case "must_start_on" -> {
                    if (!bound.equals(start))
                        throw new IllegalArgumentException("task must start on " + bound);
                }
                case "must_finish_on" -> {
                    if (!bound.equals(end))
                        throw new IllegalArgumentException("task must finish on " + bound);
                }
                case "start_no_earlier_than" -> {
                    if (start != null && start.compareTo(bound) < 0)
                        throw new IllegalArgumentException("task cannot start before " + bound);
                }
                case "start_no_later_than" -> {
                    if (start != null && start.compareTo(bound) > 0)
                        throw new IllegalArgumentException("task cannot start after " + bound);
                }
                case "finish_no_earlier_than" -> {
                    if (end != null && end.compareTo(bound) < 0)
                        throw new IllegalArgumentException("task cannot finish before " + bound);
                }
                case "finish_no_later_than" -> {
                    if (end != null && end.compareTo(bound) > 0)
                        throw new IllegalArgumentException("task cannot finish after " + bound);
                }
                default -> { }
            }
        }
        if ("none".equals(constraint) && row.get("due_date") != null && end != null
                && end.compareTo(str(row.get("due_date"))) > 0)
            throw new IllegalArgumentException("task cannot finish after due_date " + row.get("due_date"));
        if (row.get("project_id") != null) {
            int projectId = (int) Values.num(row.get("project_id"));
            List<Map<String, Object>> projects = env.read("project.project", List.of(projectId),
                    List.of("deadline"));
            if (!projects.isEmpty() && projects.get(0).get("deadline") != null
                    && end != null && end.compareTo(str(projects.get(0).get("deadline"))) > 0)
                throw new IllegalArgumentException("task cannot finish after project deadline "
                        + projects.get(0).get("deadline"));
            if (start != null && end != null) {
                List<Map<String, Object>> blackouts = env.searchRead(
                        "project.environment.constraint", Query.of().domain(List.of("&", "&",
                                List.of("active", "=", true),
                                List.of("project_id", "=", projectId),
                                List.of("date_start", "<=", end))),
                        List.of("date_start", "date_end"));
                for (Map<String, Object> b : blackouts) {
                    String from = str(b.get("date_start"));
                    String to = str(b.get("date_end"));
                    if (from != null && to != null && start.compareTo(to) <= 0
                            && end.compareTo(from) >= 0)
                        throw new IllegalArgumentException("task overlaps environmental blackout "
                                + from + ".." + to);
                }
            }
        }
    }

    /** Structured projection consumed by the Gantt view. */
    public static Map<String, Object> ganttData(Env env, List<Object> domain,
                                                Map<String, Object> kw) throws Exception {
        SchedulePlan plan = loadAndCompute(env, domain);
        List<Integer> ids = new ArrayList<>(plan.nodes().keySet());
        List<Map<String, Object>> dependencies = ids.isEmpty() ? List.of()
                : env.searchRead("project.task.dependency", Query.of().domain(List.of(
                        "&", "&", List.of("active", "=", true),
                        List.of("predecessor_id", "in", ids),
                        List.of("successor_id", "in", ids))),
                        List.of("id", "predecessor_id", "successor_id", "enforcement",
                                "origin", "relation_type", "lag_days"));
        List<Map<String, Object>> tasks = new ArrayList<>();
        List<Map<String, Object>> constraints = new ArrayList<>();
        for (TaskNode node : plan.nodes().values()) {
            Map<String, Object> row = node.toMap();
            Map<String, Object> stored = env.read("project.task", List.of(node.id()),
                    List.of("name", "project_id")).get(0);
            row.put("name", stored.get("name"));
            row.put("project_id", stored.get("project_id"));
            tasks.add(row);
            if (!"none".equals(node.dateConstraint()) && node.constraintDate() != null) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("task_id", node.id());
                c.put("date_constraint", node.dateConstraint());
                c.put("constraint_date", node.constraintDate());
                constraints.add(c);
            }
        }
        List<Map<String, Object>> diags = new ArrayList<>();
        for (Diagnostic d : plan.diagnostics()) diags.add(d.toMap());
        List<Map<String, Object>> loads = new ArrayList<>();
        for (ResourceLoad load : plan.resourceLoad()) loads.add(load.toMap());
        String scale = kw == null || kw.get("scale") == null ? "week" : String.valueOf(kw.get("scale"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scale", scale);
        List<String> days = plan.workingDays();
        out.put("date_start", days.isEmpty() ? plan.projectFinish() : days.get(0));
        out.put("date_end", plan.projectFinish());
        out.put("project_finish", plan.projectFinish());
        out.put("tasks", tasks);
        out.put("dependencies", dependencies);
        out.put("constraints", constraints);
        out.put("resource_load", loads);
        out.put("diagnostics", diags);
        out.put("critical_path", plan.criticalPath());
        return out;
    }
}
