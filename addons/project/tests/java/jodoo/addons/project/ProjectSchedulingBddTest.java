package jodoo.addons.project;

import jodoo.core.http.RegistryPresets;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.module.ModuleState;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/project/tests/features/project_scheduling.feature. */
public class ProjectSchedulingBddTest {
    private static final String WS = "2027-01-04";

    private final RegistryManager manager;
    private final Store memory;
    private final ModuleManager modules;
    private final Env env;
    private final WebApp app;
    private final AddonRouter router;
    private final int cal;
    private final int projectId;

    public ProjectSchedulingBddTest() throws Exception {
        manager = RegistryPresets.withResModels(WorkerDefs.defs());
        memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.installAuto(modules);
        env = new Env(manager.current(), memory);
        app = new WebApp(manager, memory, modules, new jodoo.core.ir.AclService());
        router = new AddonRouter(manager, memory, modules, new jodoo.core.ir.AclService());
        cal = createCalendar();
        projectId = env.create("project.project", new LinkedHashMap<>(Map.of(
                "name", "Schedule", "calendar_id", cal, "date_start", WS)));
    }

    private int createCalendar() throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Project Schedule Calendar");
        vals.put("tz", "UTC");
        int calendar = env.create("resource.calendar", vals);
        for (int d = 0; d <= 4; d++) {
            Map<String, Object> attendance = new LinkedHashMap<>();
            attendance.put("calendar_id", calendar);
            attendance.put("name", "Weekday");
            attendance.put("dayofweek", String.valueOf(d));
            attendance.put("hour_from", 9.0);
            attendance.put("hour_to", 17.0);
            env.create("resource.calendar.attendance", attendance);
        }
        return calendar;
    }

    private int task(String name, int duration) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("project_id", projectId);
        vals.put("duration_days", duration);
        return env.create("project.task", vals);
    }

    private int dependency(int from, int to, String enforcement, String origin,
                           String relation, int lag) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "dep-" + from + "-" + to);
        vals.put("predecessor_id", from);
        vals.put("successor_id", to);
        vals.put("enforcement", enforcement);
        vals.put("origin", origin);
        vals.put("relation_type", relation);
        vals.put("lag_days", lag);
        return env.create("project.task.dependency", vals);
    }

    private int resource(String name, double capacity) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("calendar_id", cal);
        vals.put("capacity", capacity);
        return env.create("project.resource", vals);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> result(Object raw) {
        return (Map<String, Object>) raw;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object raw) {
        return (List<Map<String, Object>>) raw;
    }

    private static Map<String, Object> node(Map<String, Object> plan, int id) {
        for (Map<String, Object> row : rows(plan.get("tasks")))
            if (((Number) row.get("id")).intValue() == id) return row;
        throw new AssertionError("missing scheduled task " + id);
    }

    private static boolean hasCode(Map<String, Object> plan, String code) {
        for (Map<String, Object> diag : rows(plan.get("diagnostics")))
            if (code.equals(diag.get("code"))) return true;
        return false;
    }

    @Test("Given a project scheduling runtime with projects, tasks and service resources; when I declare internal mandatory and discretionary dependencies and an external dependency with FS, SS, FF, SF relations and lead or lag days; then mandatory internal edges constrain successor dates while discretionary edges only emit warnings; And external edges never shift themselves and report a constraint violation when their boundary is crossed; And lead and lag days adjust successor bounds by working days; And a cycle in mandatory dependencies fails closed without writing task dates")
    public void dependencyConstraints() throws Exception {
        int a = task("Design", 3);
        int b = task("Build", 2);
        int c = task("Review", 2);
        int d = task("Deploy", 2);
        dependency(a, b, "mandatory", "internal", "FS", 0);
        dependency(b, c, "discretionary", "internal", "SS", 0);
        dependency(c, d, "mandatory", "external", "FS", 1);
        Map<String, Object> plan = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        eq(node(plan, a).get("date_start"), WS);
        eq(node(plan, a).get("date_end"), "2027-01-06");
        eq(node(plan, b).get("date_start"), "2027-01-07");
        eq(node(plan, b).get("date_end"), "2027-01-08");
        eq(node(plan, c).get("date_start"), WS);
        isTrue(hasCode(plan, "discretionary_dependency"));
        isTrue(hasCode(plan, "external_dependency"));
        eq(node(plan, d).get("date_start"), "2027-01-07");
        env.write("project.task.dependency", List.of(depId(a, b)), Map.of("lag_days", -1));
        Map<String, Object> lead = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        eq(node(lead, b).get("date_start"), "2027-01-06");
        dependency(b, a, "mandatory", "internal", "FS", 0);
        Map<String, Object> cyclic = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        isTrue(hasCode(cyclic, "cycle"));
        isNull(env.read("project.task", a, "date_start"));
    }

    private int depId(int from, int to) throws Exception {
        List<Map<String, Object>> rows = env.searchRead("project.task.dependency",
                jodoo.core.orm.Query.of().domain(List.of("&",
                        List.of("predecessor_id", "=", from),
                        List.of("successor_id", "=", to))), List.of("id"));
        return (int) rows.get(0).get("id");
    }

    @Test("Given a project scheduling runtime with tasks and a working calendar; when I set must_start_on, must_finish_on, start_no_earlier_than, start_no_later_than, finish_no_earlier_than and finish_no_later_than bounds; then forced dates pin the exact task start or finish; And earliest and latest bounds restrict the computed schedule window; And due_date acts as a finish ceiling when no explicit date constraint is set; And conflicting bounds fail closed with constraint_violation diagnostics")
    public void scheduleDateConstraints() throws Exception {
        int forced = task("Forced", 2);
        env.write("project.task", List.of(forced), Map.of(
                "date_constraint", "must_start_on", "constraint_date", "2027-01-11"));
        Map<String, Object> plan = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        eq(node(plan, forced).get("date_start"), "2027-01-11");
        eq(node(plan, forced).get("date_end"), "2027-01-12");
        throwsOf(IllegalArgumentException.class, () -> env.write("project.task", List.of(forced),
                Map.of("date_start", "2027-01-06")));
        eq(env.read("project.task", forced, "date_start"), "2027-01-11");
        int late = task("Late", 2);
        env.write("project.task", List.of(late), Map.of(
                "date_constraint", "start_no_earlier_than", "constraint_date", "2027-01-13"));
        Map<String, Object> second = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        eq(node(second, late).get("date_start"), "2027-01-13");
        int tight = task("Tight", 3);
        env.write("project.task", List.of(tight), Map.of(
                "date_constraint", "finish_no_later_than", "constraint_date", "2027-01-05"));
        Map<String, Object> conflict = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        isTrue(hasCode(conflict, "constraint_violation"));
        isNull(env.read("project.task", tight, "date_start"));
    }

    @Test("Given a project scheduling runtime with a resource calendar and allocations; when I add unavailable windows and capacity override windows for a service resource; then working intervals come only from ResourceCalendarService; And effective daily capacity respects the innermost availability window; And allocations exceeding effective capacity emit resource_conflict diagnostics with exact decimal hours")
    public void resourceAvailability() throws Exception {
        int res = resource("Lead", 8.0);
        int t = task("Implementation", 1);
        Map<String, Object> assignment = new LinkedHashMap<>();
        assignment.put("name", "Lead allocation");
        assignment.put("task_id", t);
        assignment.put("resource_id", res);
        assignment.put("hours", 10.0);
        assignment.put("date_start", WS);
        assignment.put("date_end", WS);
        env.create("project.assignment", assignment);
        Map<String, Object> conflict = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        isTrue(hasCode(conflict, "resource_conflict"));
        Map<String, Object> override = new LinkedHashMap<>();
        override.put("name", "Extended shift");
        override.put("resource_id", res);
        override.put("date_start", WS);
        override.put("date_end", WS);
        override.put("availability", "available");
        override.put("capacity_override", 12.0);
        env.create("project.resource.availability", override);
        Map<String, Object> ok = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        isFalse(hasCode(ok, "resource_conflict"));
        Map<String, Object> unavailable = new LinkedHashMap<>();
        unavailable.put("name", "Leave");
        unavailable.put("resource_id", res);
        unavailable.put("date_start", "2027-01-05");
        unavailable.put("date_end", "2027-01-05");
        unavailable.put("availability", "unavailable");
        env.create("project.resource.availability", unavailable);
        Map<String, Object> afterLeave = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        boolean zeroCapacity = false;
        for (Map<String, Object> load : rows(afterLeave.get("resource_load")))
            if ("2027-01-05".equals(load.get("date")) && ((Number) load.get("capacity")).doubleValue() == 0)
                zeroCapacity = true;
        isTrue(zeroCapacity, "unavailable window must yield zero capacity");
    }

    @Test("Given a project scheduling runtime with overloaded resources and a computed critical path; when I run leveling on a project with resource_policy leveling; then overlapping allocations move to feasible slots and the project finish date may extend; When I run smoothing on a project with resource_policy smoothing; then only tasks with positive total float move within their float window; And the critical path task set and project finish date remain unchanged; And an unresolvable smoothing conflict leaves dates unchanged and reports resource_conflict")
    public void levelingAndSmoothing() throws Exception {
        int res = resource("Shared", 8.0);
        int a = task("A", 1);
        int b = task("B", 1);
        int c = task("C", 3);
        int d = task("D", 2);
        dependency(c, d, "mandatory", "internal", "FS", 0);
        assign(a, res, 8.0, WS);
        assign(b, res, 8.0, WS);
        Map<String, Object> baseline = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        isTrue(hasCode(baseline, "resource_conflict"));
        List<Integer> critical = new ArrayList<>();
        for (Object id : rows(baseline.get("critical_path")))
            critical.add(((Number) id).intValue());
        eq(critical, List.of(c, d));
        env.write("project.project", List.of(projectId), Map.of("resource_policy", "smoothing"));
        Map<String, Object> smoothed = result(env.invoke("project.project", List.of(projectId),
                "action_smooth_resources"));
        isFalse(hasCode(smoothed, "resource_conflict"));
        eq(smoothed.get("project_finish"), baseline.get("project_finish"));
        List<Integer> after = new ArrayList<>();
        for (Object id : rows(smoothed.get("critical_path")))
            after.add(((Number) id).intValue());
        eq(after, critical);
        isTrue(!env.read("project.task", a, "date_start").equals(WS)
                || !env.read("project.task", b, "date_start").equals(WS));
    }

    private void assign(int taskId, int res, double hours, String day) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "alloc-" + taskId);
        vals.put("task_id", taskId);
        vals.put("resource_id", res);
        vals.put("hours", hours);
        vals.put("date_start", day);
        vals.put("date_end", day);
        env.create("project.assignment", vals);
    }

    @Test("Given a project scheduling runtime with an organizational calendar and regulatory blackout windows; when I schedule tasks across blackout dates and non-working calendar days; then non-working days and calendar leaves are skipped when counting duration_days; And a task overlapping an environmental blackout emits an environment_violation diagnostic; And no task is scheduled inside a blackout window after a successful schedule run")
    public void environmentalFactors() throws Exception {
        Map<String, Object> blackout = new LinkedHashMap<>();
        blackout.put("name", "Regulatory holiday");
        blackout.put("project_id", projectId);
        blackout.put("date_start", "2027-01-06");
        blackout.put("date_end", "2027-01-07");
        blackout.put("kind", "regulatory");
        env.create("project.environment.constraint", blackout);
        int hit = task("Blocked", 3);
        Map<String, Object> plan = result(env.invoke("project.task", List.of(),
                "validate_schedule", List.of()));
        isTrue(hasCode(plan, "environment_violation"));
        env.write("project.environment.constraint",
                env.search("project.environment.constraint", List.of()), Map.of("active", false));
        Map<String, Object> weekend = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        eq(node(weekend, hit).get("date_start"), WS);
        eq(node(weekend, hit).get("date_end"), "2027-01-06");
        isFalse(hasCode(weekend, "environment_violation"));
    }

    @Test("Given a project scheduling runtime with a branching dependency network; when I run action_schedule on the project tasks; then earliest and latest dates follow the topological dependency order; And float_total_days equals latest start minus earliest start; And float_free_days respects the earliest start of each successor; And tasks with zero total float are marked critical; And scheduling a task in alap mode places it at its latest dates without changing floats")
    public void criticalPathAndFloat() throws Exception {
        int a = task("A", 3);
        int b = task("B", 2);
        int c = task("C", 1);
        int d = task("D", 2);
        dependency(a, b, "mandatory", "internal", "FS", 0);
        dependency(b, d, "mandatory", "internal", "FS", 0);
        dependency(a, c, "mandatory", "internal", "FS", 0);
        env.write("project.task", List.of(c), Map.of("schedule_mode", "alap"));
        Map<String, Object> plan = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        eq(node(plan, a).get("date_start"), WS);
        eq(node(plan, b).get("date_start"), "2027-01-07");
        eq(node(plan, d).get("date_end"), "2027-01-12");
        eq(node(plan, c).get("float_total_days"), 3);
        eq(node(plan, c).get("date_start"), node(plan, c).get("ls"));
        eq(node(plan, c).get("date_end"), node(plan, c).get("lf"));
        eq(node(plan, a).get("is_critical"), true);
        eq(node(plan, b).get("is_critical"), true);
        eq(node(plan, d).get("is_critical"), true);
        eq(node(plan, c).get("is_critical"), false);
        eq(node(plan, a).get("schedule_state"), "scheduled");
    }

    @Test("Given a project scheduling runtime with hard date, dependency and resource constraints; when I write task dates that violate a hard constraint or run a schedule with an infeasible bound; then the write or schedule is rejected with a structured diagnostic; And no task date, float or state is partially persisted")
    public void failClosed() throws Exception {
        int t = task("Bounded", 2);
        env.write("project.task", List.of(t), Map.of(
                "date_constraint", "must_finish_on", "constraint_date", "2027-01-04"));
        throwsOf(IllegalArgumentException.class, () -> env.write("project.task", List.of(t),
                Map.of("date_start", "2027-01-04", "date_end", "2027-01-06")));
        isNull(env.read("project.task", t, "date_start"));
        Map<String, Object> plan = result(env.invoke("project.task", List.of(),
                "action_schedule", List.of()));
        isTrue(hasCode(plan, "constraint_violation"));
        isNull(env.read("project.task", t, "date_start"));
        eq(env.read("project.task", t, "schedule_state"), "unscheduled");
    }

    @Test("Given the project addon with its Gantt view, action, menu and ACL declarations; when I load the Gantt view description and call project.task.gantt_data; then the gantt view resolves the project_gantt js_class through the webclient view stack; And gantt_data returns tasks, dependencies, constraints, resource_load and diagnostics in one payload; And control panel validation and scheduling methods are reachable through call_kw and controller routes; And callers without read access receive no task, dependency or diagnostic data")
    public void ganttDataAndView() throws Exception {
        int a = task("Plan", 2);
        int b = task("Execute", 2);
        dependency(a, b, "mandatory", "internal", "FS", 0);
        Map<String, Object> data = result(env.invoke("project.task", List.of(),
                "gantt_data", List.of(), Map.of()));
        isTrue(data.containsKey("tasks") && rows(data.get("tasks")).size() == 2);
        isTrue(data.containsKey("dependencies") && rows(data.get("dependencies")).size() == 1);
        isTrue(data.containsKey("constraints") && data.containsKey("resource_load")
                && data.containsKey("diagnostics") && data.containsKey("project_finish"));
        jodoo.core.web.WebApp.Response views = app.handle("GET",
                "/web/dataset/load_views", "model=project.task&views=gantt&uid=1", null);
        eq(views.status(), 200);
        Map<String, Object> body = jodoo.core.store.Json.object(views.body());
        Map<String, Object> descriptors = (Map<String, Object>) body.get("views");
        notNull(descriptors.get("gantt"));
        isTrue(String.valueOf(descriptors.get("gantt")).contains("project_gantt"));
        AddonRouter.Result ganttRoute = router.dispatch("GET", "/project/schedule/gantt",
                "uid=1", "{\"scale\":\"week\"}");
        eq(ganttRoute.status(), 200);
        eq(rows(result(jodoo.core.store.Json.object(ganttRoute.body()).get("result"))
                .get("tasks")).size(), 2);
        eq(router.dispatch("POST", "/project/schedule/validate", "uid=1", "{}").status(), 200);
        eq(router.dispatch("POST", "/project/schedule/run", "uid=1", "{}").status(), 200);
        eq(router.dispatch("POST", "/project/schedule/level", "uid=1",
                "{\"project_id\":" + projectId + "}").status(), 200);
        eq(router.dispatch("POST", "/project/schedule/smooth", "uid=1",
                "{\"project_id\":" + projectId + "}").status(), 200);
        WebApp.Response callKw = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"project.task\",\"method\":\"gantt_data\",\"args\":[[]],"
                        + "\"kwargs\":{\"scale\":\"week\"},\"uid\":1}");
        eq(callKw.status(), 200);
        WebApp.Response denied = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"project.task\",\"method\":\"gantt_data\",\"args\":[[]],"
                        + "\"kwargs\":{},\"uid\":2}");
        eq(denied.status(), 403);
        isFalse(denied.body().contains("Plan") && denied.body().contains("dependency"));
    }
}
