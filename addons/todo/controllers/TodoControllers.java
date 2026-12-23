package jodoo.addons.todo.controllers;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/**
 * Java implementation of the {@code todo} addon HTTP controller routes,
 * corresponding to Odoo's {@code controllers/*.py} directory.
 *
 * <p>Every route is backed by a compiled Java handler and dispatches through
 * {@link Env} so the caller's registry generation and three-layer ACL apply.</p>
 */
public final class TodoControllers implements AddonCode {
    @Override
    public String addon() { return "todo"; }

    /** HTTP controller routes backed by Java handlers, analogous to Odoo @http.route. */
    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("todo", "/todo/ping", List.of("GET"),
                        "none", "json", null, (env, req) -> Map.of("status", "ok", "addon", "todo")),
                AddonController.code("todo", "/todo/board/banner", List.of("GET"),
                        "none", "http", "text/plain; charset=utf-8", (env, req) -> "todo board ready"),
                AddonController.code("todo", "/todo/board/summary", List.of("GET"),
                        "public", "json", null, (env, req) -> env.invoke("todo.task", List.of(), "board_summary")),
                AddonController.code("todo", "/todo/task/<int:id>/start", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_start")),
                AddonController.code("todo", "/todo/task/<int:id>/reset", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_reset")),
                AddonController.code("todo", "/todo/task/<int:id>/done", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_done")),
                AddonController.code("todo", "/todo/task/<int:id>/star", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req, "action_toggle_star")),
                AddonController.code("todo", "/todo/task/<int:id>/priority", List.of("POST"),
                        "user", "json", null, (env, req) -> invokeTask(env, req,
                                "action_set_priority", req.body().get("priority"))),
                AddonController.code("todo", "/todo/code/info", List.of("GET"),
                        "none", "json", null, (env, req) -> Map.of("addon", "todo", "engine", "java")),
                AddonController.code("todo", "/todo/task/<int:id>/postpone", List.of("POST"),
                        "user", "json", null, this::postponeEndpoint),
                AddonController.code("todo", "/todo/task/escalate_overdue", List.of("POST"),
                        "user", "json", null, this::escalateEndpoint));
    }

    private static Object invokeTask(Env env, AddonController.Request req,
                                     String method, Object... args) throws Exception {
        int id = ((Number) req.path().get("id")).intValue();
        return env.invoke("todo.task", List.of(id), method, args);
    }

    private Object postponeEndpoint(Env env, AddonController.Request req) throws Exception {
        Object raw = req.body().get("days");
        if (raw == null) raw = req.query().get("days");
        Object id = req.path().get("id");
        return env.invoke("todo.task", List.of(((Number) id).intValue()),
                "action_postpone", raw);
    }

    private Object escalateEndpoint(Env env, AddonController.Request req) throws Exception {
        return env.invoke("todo.task", List.of(), "action_escalate_overdue");
    }
}
