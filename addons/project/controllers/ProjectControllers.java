package jodoo.addons.project.controllers;

import jodoo.core.http.Controller;
import jodoo.core.http.Response;
import jodoo.core.http.route;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/**
 * Odoo-style HTTP controller routes for the {@code project} addon,
 * corresponding to Odoo's {@code controllers/*.py} directory.
 *
 * <p>Every route is a {@code @route} method on a {@link Controller} subclass and
 * dispatches through {@link Env} so the caller's registry generation and
 * three-layer ACL apply.</p>
 */
public final class ProjectControllers extends Controller implements AddonCode {
    @Override
    public String addon() { return "project"; }

    @Override
    public List<Class<? extends Controller>> controllerClasses() {
        return List.of(ProjectControllers.class);
    }

    @route(value = "/project/ping", type = "json", auth = "none", methods = {"GET"})
    public Object ping() {
        return Map.of("status", "ok", "addon", "project");
    }

    @route(value = "/project/board/banner", type = "http", auth = "none", methods = {"GET"})
    public Response banner() {
        return request().make_response("project board ready",
                List.of(), 200, "text/plain; charset=utf-8");
    }

    @route(value = "/project/board/summary", type = "json", auth = "public", methods = {"GET"})
    public Object boardSummary() throws Exception {
        return request().env().invoke("project.task", List.of(), "board_summary");
    }

    @route(value = "/project/task/<int:id>/start", type = "json", methods = {"POST"})
    public Object taskStart(AddonController.Request req) throws Exception {
        return invokeTask(request().env(), req, "action_start");
    }

    @route(value = "/project/task/<int:id>/reset", type = "json", methods = {"POST"})
    public Object taskReset(AddonController.Request req) throws Exception {
        return invokeTask(request().env(), req, "action_reset");
    }

    @route(value = "/project/task/<int:id>/done", type = "json", methods = {"POST"})
    public Object taskDone(AddonController.Request req) throws Exception {
        return invokeTask(request().env(), req, "action_done");
    }

    @route(value = "/project/task/<int:id>/star", type = "json", methods = {"POST"})
    public Object taskStar(AddonController.Request req) throws Exception {
        return invokeTask(request().env(), req, "action_toggle_star");
    }

    @route(value = "/project/task/<int:id>/priority", type = "json", methods = {"POST"})
    public Object taskPriority(AddonController.Request req) throws Exception {
        return invokeTask(request().env(), req, "action_set_priority",
                requestValue(req, "priority"));
    }

    @route(value = "/project/code/info", type = "json", auth = "none", methods = {"GET"})
    public Object codeInfo() {
        return Map.of("addon", "project", "engine", "java");
    }

    @route(value = "/project/task/<int:id>/postpone", type = "json", methods = {"POST"})
    public Object taskPostpone(AddonController.Request req) throws Exception {
        return postponeEndpoint(request().env(), req);
    }

    @route(value = "/project/task/escalate_overdue", type = "json", methods = {"POST"})
    public Object taskEscalateOverdue() throws Exception {
        return escalateEndpoint(request().env());
    }

    @route(value = "/project/task/<int:id>/assign", type = "json", methods = {"POST"})
    public Object taskAssign(AddonController.Request req) throws Exception {
        return assignEndpoint(request().env(), req);
    }

    @route(value = "/project/task/<int:id>/log_time", type = "json", methods = {"POST"})
    public Object taskLogTime(AddonController.Request req) throws Exception {
        return logTimeEndpoint(request().env(), req);
    }

    @route(value = "/project/project/<int:id>/start", type = "json", methods = {"POST"})
    public Object projectStart(AddonController.Request req) throws Exception {
        return invokeProject(request().env(), req, "action_start");
    }

    @route(value = "/project/project/<int:id>/complete", type = "json", methods = {"POST"})
    public Object projectComplete(AddonController.Request req) throws Exception {
        return invokeProject(request().env(), req, "action_complete");
    }

    @route(value = "/project/project/<int:id>/summary", type = "json", auth = "public",
            methods = {"GET"})
    public Object projectSummary(AddonController.Request req) throws Exception {
        return invokeProject(request().env(), req, "project_summary");
    }

    @route(value = "/project/resource/<int:id>/workload", type = "json", auth = "public",
            methods = {"GET"})
    public Object resourceWorkload(AddonController.Request req) throws Exception {
        return workloadEndpoint(request().env(), req);
    }

    @route(value = "/project/service/<int:id>/quote", type = "json", auth = "public",
            methods = {"GET"})
    public Object serviceQuote(AddonController.Request req) throws Exception {
        return quoteEndpoint(request().env(), req);
    }

    @route(value = "/project/assignment/<int:id>/confirm", type = "json", methods = {"POST"})
    public Object assignmentConfirm(AddonController.Request req) throws Exception {
        return invokeAssignment(request().env(), req, "action_confirm");
    }

    @route(value = "/project/assignment/<int:id>/done", type = "json", methods = {"POST"})
    public Object assignmentDone(AddonController.Request req) throws Exception {
        return invokeAssignment(request().env(), req, "action_done");
    }

    @route(value = "/project/assignment/<int:id>/cancel", type = "json", methods = {"POST"})
    public Object assignmentCancel(AddonController.Request req) throws Exception {
        return invokeAssignment(request().env(), req, "action_cancel");
    }

    @route(value = "/project/assignment/<int:id>/reassign", type = "json", methods = {"POST"})
    public Object assignmentReassign(AddonController.Request req) throws Exception {
        return reassignEndpoint(request().env(), req);
    }

    @route(value = "/project/schedule/gantt", type = "json", methods = {"GET"})
    public Object scheduleGantt(AddonController.Request req) throws Exception {
        return ganttEndpoint(request().env(), req);
    }

    @route(value = "/project/schedule/validate", type = "json", methods = {"POST"})
    public Object scheduleValidate(AddonController.Request req) throws Exception {
        return request().env().invoke("project.task", List.of(),
                "validate_schedule", scheduleDomain(req));
    }

    @route(value = "/project/schedule/run", type = "json", methods = {"POST"})
    public Object scheduleRun(AddonController.Request req) throws Exception {
        return request().env().invoke("project.task", List.of(),
                "action_schedule", scheduleDomain(req));
    }

    @route(value = "/project/schedule/level", type = "json", methods = {"POST"})
    public Object scheduleLevel(AddonController.Request req) throws Exception {
        return levelEndpoint(request().env(), req, "action_level_resources");
    }

    @route(value = "/project/schedule/smooth", type = "json", methods = {"POST"})
    public Object scheduleSmooth(AddonController.Request req) throws Exception {
        return levelEndpoint(request().env(), req, "action_smooth_resources");
    }

    private static Object invokeTask(Env env, AddonController.Request req,
                                     String method, Object... args) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.task", List.of(id), method, args);
    }

    private static Object invokeProject(Env env, AddonController.Request req,
                                        String method) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.project", List.of(id), method);
    }

    private static Object invokeAssignment(Env env, AddonController.Request req,
                                           String method, Object... args) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.assignment", List.of(id), method, args);
    }

    private static Object requestValue(AddonController.Request req, String key) {
        Object value = req.body().get(key);
        return value != null ? value : req.query().get(key);
    }

    private static Object postponeEndpoint(Env env, AddonController.Request req) throws Exception {
        Object raw = requestValue(req, "days");
        Object id = req.path().get("id");
        return env.invoke("project.task", List.of(((Number) id).intValue()),
                "action_postpone", raw);
    }

    private static Object escalateEndpoint(Env env) throws Exception {
        return env.invoke("project.task", List.of(), "action_escalate_overdue");
    }

    private static Object assignEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.task", List.of(id), "action_assign_resource",
                requestValue(req, "resource_id"), requestValue(req, "hours"));
    }

    private static Object logTimeEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.task", List.of(id), "action_log_time",
                requestValue(req, "hours"));
    }

    private static Object workloadEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.resource", List.of(id), "workload_summary");
    }

    private static Object quoteEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.service", List.of(id), "calculate_cost",
                requestValue(req, "hours"));
    }

    @SuppressWarnings("unchecked")
    private static List<Object> scheduleDomain(AddonController.Request req) {
        Object raw = requestValue(req, "domain");
        return raw instanceof List<?> list ? (List<Object>) list : List.of();
    }

    private static Object ganttEndpoint(Env env, AddonController.Request req) throws Exception {
        Object scale = requestValue(req, "scale");
        Map<String, Object> kw = scale == null ? Map.of() : Map.of("scale", String.valueOf(scale));
        return env.invoke("project.task", List.of(), "gantt_data", scheduleDomain(req), kw);
    }

    private static Object levelEndpoint(Env env, AddonController.Request req,
                                        String method) throws Exception {
        Object raw = requestValue(req, "project_id");
        int projectId = raw instanceof Number n ? n.intValue() : 0;
        if (projectId <= 0) {
            List<Integer> projects = env.search("project.project", List.of());
            if (projects.isEmpty()) throw new IllegalArgumentException("no project available");
            projectId = projects.get(0);
        }
        return env.invoke("project.project", List.of(projectId), method);
    }

    private static Object reassignEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.assignment", List.of(id), "action_reassign",
                requestValue(req, "resource_id"));
    }
}
