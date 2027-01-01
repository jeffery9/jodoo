package jodoo.addons.project.controllers;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/**
 * Java implementation of the {@code project} addon HTTP controller routes,
 * corresponding to Odoo's {@code controllers/*.py} directory.
 *
 * <p>Every route is backed by a compiled Java handler and dispatches through
 * {@link Env} so the caller's registry generation and three-layer ACL apply.</p>
 */
public final class ProjectControllers implements AddonCode {
    @Override
    public String addon() { return "project"; }

    /** HTTP controller routes backed by Java handlers, analogous to Odoo @http.route. */
    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("project", "/project/ping", List.of("GET"),
                        "none", "json", null, (env, req) -> Map.of("status", "ok", "addon", "project")),
                AddonController.code("project", "/project/board/banner", List.of("GET"),
                        "none", "http", "text/plain; charset=utf-8", (env, req) -> "project board ready"),
                AddonController.code("project", "/project/board/summary", List.of("GET"),
                        "public", "json", null, (env, req) -> env.invoke("project.task", List.of(), "board_summary")),
                AddonController.code("project", "/project/task/<int:id>/start", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_start")),
                AddonController.code("project", "/project/task/<int:id>/reset", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_reset")),
                AddonController.code("project", "/project/task/<int:id>/done", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_done")),
                AddonController.code("project", "/project/task/<int:id>/star", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_toggle_star")),
                AddonController.code("project", "/project/task/<int:id>/priority", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req,
                                "action_set_priority", req.body().get("priority"))),
                AddonController.code("project", "/project/code/info", List.of("GET"),
                        "none", "json", null, (env, req) -> Map.of("addon", "project", "engine", "java")),
                AddonController.code("project", "/project/task/<int:id>/postpone", List.of("POST"),
                        "user", "json", null, this::postponeEndpoint),
                AddonController.code("project", "/project/task/escalate_overdue", List.of("POST"),
                        "user", "json", null, this::escalateEndpoint),
                AddonController.code("project", "/project/task/<int:id>/assign", List.of("POST"),
                        "user", "json", null, this::assignEndpoint),
                AddonController.code("project", "/project/task/<int:id>/log_time", List.of("POST"),
                        "user", "json", null, this::logTimeEndpoint),
                AddonController.code("project", "/project/project/<int:id>/start", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeProject(env, req, "action_start")),
                AddonController.code("project", "/project/project/<int:id>/complete", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeProject(env, req, "action_complete")),
                AddonController.code("project", "/project/project/<int:id>/summary", List.of("GET"),
                        "public", "json", null, (env, req) -> invokeProject(env, req, "project_summary")),
                AddonController.code("project", "/project/resource/<int:id>/workload", List.of("GET"),
                        "public", "json", null, this::workloadEndpoint),
                AddonController.code("project", "/project/service/<int:id>/quote", List.of("GET"),
                        "public", "json", null, this::quoteEndpoint),
                AddonController.code("project", "/project/assignment/<int:id>/confirm", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeAssignment(env, req, "action_confirm")),
                AddonController.code("project", "/project/assignment/<int:id>/done", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeAssignment(env, req, "action_done")),
                AddonController.code("project", "/project/assignment/<int:id>/cancel", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeAssignment(env, req, "action_cancel")),
                AddonController.code("project", "/project/assignment/<int:id>/reassign", List.of("POST"),
                        "user", "json", null, this::reassignEndpoint),
                AddonController.code("project", "/project/schedule/gantt", List.of("GET"),
                        "user", "json", null, ProjectControllers::ganttEndpoint),
                AddonController.code("project", "/project/schedule/validate", List.of("POST"),
                        "user", "json", null, (env, req) -> env.invoke("project.task",
                                List.of(), "validate_schedule", scheduleDomain(req))),
                AddonController.code("project", "/project/schedule/run", List.of("POST"),
                        "user", "json", null, (env, req) -> env.invoke("project.task",
                                List.of(), "action_schedule", scheduleDomain(req))),
                AddonController.code("project", "/project/schedule/level", List.of("POST"),
                        "user", "json", null, (env, req) -> levelEndpoint(env, req, "action_level_resources")),
                AddonController.code("project", "/project/schedule/smooth", List.of("POST"),
                        "user", "json", null, (env, req) -> levelEndpoint(env, req, "action_smooth_resources")));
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

    private Object postponeEndpoint(Env env, AddonController.Request req) throws Exception {
        Object raw = requestValue(req, "days");
        Object id = req.path().get("id");
        return env.invoke("project.task", List.of(((Number) id).intValue()),
                "action_postpone", raw);
    }

    private Object escalateEndpoint(Env env, AddonController.Request req) throws Exception {
        return env.invoke("project.task", List.of(), "action_escalate_overdue");
    }

    private Object assignEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.task", List.of(id), "action_assign_resource",
                requestValue(req, "resource_id"), requestValue(req, "hours"));
    }

    private Object logTimeEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.task", List.of(id), "action_log_time",
                requestValue(req, "hours"));
    }

    private Object workloadEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.resource", List.of(id), "workload_summary");
    }

    private Object quoteEndpoint(Env env, AddonController.Request req) throws Exception {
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

    private Object reassignEndpoint(Env env, AddonController.Request req) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("project.assignment", List.of(id), "action_reassign",
                requestValue(req, "resource_id"));
    }
}
