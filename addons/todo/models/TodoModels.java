package jodoo.addons.todo.models;

import jodoo.core.Call;
import jodoo.core.FieldDef;
import jodoo.core.FieldType;
import jodoo.core.Values;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java implementation of the {@code todo} addon models, fields and method layers,
 * corresponding to Odoo's {@code models/*.py} directory.
 *
 * <p>Declared under {@code code} in {@code manifest.toml}; compiled into the
 * classpath by the build scripts and wired into the Registry through the
 * ordinary {@code ModuleManager} lifecycle.</p>
 */
public final class TodoModels implements AddonCode {
    @Override
    public String addon() { return "todo"; }

    /** Model definitions and typed fields, equivalent to Odoo Python model classes. */
    @Override
    public List<ModelSpec> models() {
        return List.of(
                new ModelSpec("todo.project", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Project").required(true).build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("color", FieldType.INTEGER).label("Color").defaultValue(0).build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active").defaultValue(true).build())),
                new ModelSpec("todo.task", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Task").required(true).build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("state", FieldType.SELECTION).label("Status")
                                .selection("todo", "in_progress", "done", "cancelled")
                                .defaultValue("todo").build(),
                        FieldDef.of("priority", FieldType.SELECTION).label("Priority")
                                .selection("low", "normal", "high")
                                .defaultValue("normal").build(),
                        FieldDef.of("due_date", FieldType.DATE).label("Due Date").build(),
                        FieldDef.of("is_starred", FieldType.BOOLEAN).label("Starred")
                                .defaultValue(false).build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active")
                                .defaultValue(true).build(),
                        FieldDef.of("sequence", FieldType.INTEGER).label("Sequence")
                                .defaultValue(10).build(),
                        FieldDef.of("project_id", FieldType.MANY2ONE).label("Project")
                                .comodel("todo.project").ondelete("set_null").build())));
    }

    /** Model method layers: CRUD overrides, view button actions and business methods. */
    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec("todo.task", "create", this::createTask),
                new MethodSpec("todo.task", "write", this::writeTask),
                new MethodSpec("todo.task", "unlink", this::unlinkTask),
                new MethodSpec("todo.task", "search_read", this::searchReadTasks),
                new MethodSpec("todo.task", "action_start", this::actionStart),
                new MethodSpec("todo.task", "action_done", this::actionDone),
                new MethodSpec("todo.task", "action_cancel", this::actionCancel),
                new MethodSpec("todo.task", "action_reset", this::actionReset),
                new MethodSpec("todo.task", "action_toggle_star", this::actionToggleStar),
                new MethodSpec("todo.task", "action_set_priority", this::actionSetPriority),
                new MethodSpec("todo.task", "action_mark_high", this::actionMarkHigh),
                new MethodSpec("todo.task", "action_archive", this::actionArchive),
                new MethodSpec("todo.task", "action_postpone", this::actionPostpone),
                new MethodSpec("todo.task", "action_escalate_overdue", this::actionEscalateOverdue),
                new MethodSpec("todo.task", "board_summary", this::boardSummary),
                new MethodSpec("todo.project", "action_archive_tasks", this::actionArchiveTasks));
    }

    /** CRUD override: trims task names on create before delegating to the base ORM layer. */
    @SuppressWarnings("unchecked")
    private Object createTask(Call call, Object... args) throws Exception {
        Map<String, Object> vals = args.length > 0 && args[0] instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        vals.put("name", cleanName(vals.get("name")));
        Object[] next = args.length > 0 ? args.clone() : new Object[1];
        next[0] = vals;
        return call.invokeSuper(next);
    }

    /** CRUD override: trims a task name on write, rejecting blank updates. */
    @SuppressWarnings("unchecked")
    private Object writeTask(Call call, Object... args) throws Exception {
        if (args.length > 1 && args[1] instanceof Map<?, ?> m && m.containsKey("name")) {
            Map<String, Object> vals = new LinkedHashMap<>((Map<String, Object>) m);
            vals.put("name", cleanName(vals.get("name")));
            Object[] next = args.clone();
            next[1] = vals;
            return call.invokeSuper(next);
        }
        return call.invokeSuper(args);
    }

    /** CRUD override: starred tasks are protected from deletion. */
    private Object unlinkTask(Call call, Object... args) throws Exception {
        List<Integer> ids = call.ids.isEmpty()
                ? Values.idsOf(args.length > 0 ? args[0] : null) : call.ids;
        for (int id : ids)
            if (Boolean.TRUE.equals(call.env.read("todo.task", id, "is_starred")))
                throw new IllegalArgumentException("starred task cannot be deleted");
        return call.invokeSuper(args);
    }

    /** CRUD override: applies sequence, id as the default order when the caller omits one. */
    @SuppressWarnings("unchecked")
    private Object searchReadTasks(Call call, Object... args) throws Exception {
        int kwIndex = args.length - 1;
        Map<String, Object> kw = kwIndex >= 0 && args[kwIndex] instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        if (kw.get("order") == null || String.valueOf(kw.get("order")).isBlank())
            kw.put("order", "sequence, id");
        Object[] next = kwIndex >= 0 ? args.clone() : Arrays.copyOf(args, args.length + 1);
        next[kwIndex < 0 ? args.length : kwIndex] = kw;
        return call.invokeSuper(next);
    }

    private static String cleanName(Object raw) {
        String name = raw == null ? "" : String.valueOf(raw).trim();
        if (name.isEmpty()) throw new IllegalArgumentException("task name is required");
        return name;
    }

    private Object setState(Call call, String state) throws Exception {
        call.env.write("todo.task", call.ids, Map.of("state", state));
        return Boolean.TRUE;
    }

    private Object actionStart(Call call, Object... args) throws Exception {
        return setState(call, "in_progress");
    }

    /** Rejects completing a cancelled task before writing the done state. */
    private Object actionDone(Call call, Object... args) throws Exception {
        if (call.ids.size() == 1 && "cancelled".equals(call.get("state")))
            throw new IllegalArgumentException("cancelled task cannot be completed");
        return setState(call, "done");
    }

    private Object actionCancel(Call call, Object... args) throws Exception {
        return setState(call, "cancelled");
    }

    private Object actionReset(Call call, Object... args) throws Exception {
        return setState(call, "todo");
    }

    /** Toggles each record's star flag against its own current value. */
    private Object actionToggleStar(Call call, Object... args) throws Exception {
        Env env = call.env;
        for (int id : call.ids) {
            boolean starred = Boolean.TRUE.equals(env.read("todo.task", id, "is_starred"));
            env.write("todo.task", List.of(id), Map.of("is_starred", !starred));
        }
        return Boolean.TRUE;
    }

    private Object actionSetPriority(Call call, Object... args) throws Exception {
        Object priority = args.length > 0 ? args[0] : null;
        if (priority == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            priority = kw.get("priority");
        if (priority == null) throw new IllegalArgumentException("priority is required");
        call.env.write("todo.task", call.ids, Map.of("priority", String.valueOf(priority)));
        return Boolean.TRUE;
    }

    private Object actionMarkHigh(Call call, Object... args) throws Exception {
        call.env.write("todo.task", call.ids, Map.of("priority", "high"));
        return Boolean.TRUE;
    }

    private Object actionArchive(Call call, Object... args) throws Exception {
        call.env.write("todo.task", call.ids, Map.of("active", false));
        return Boolean.TRUE;
    }

    /** Groups active tasks by state for the board summary endpoint. */
    private Object boardSummary(Call call, Object... args) throws Exception {
        List<Map<String, Object>> groups = call.env.readGroup("todo.task",
                Query.of().domain(List.of(List.of("active", "=", true))),
                List.of("state"), List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by_state", groups);
        return out;
    }

    /** Archives every task belonging to the selected projects. */
    private Object actionArchiveTasks(Call call, Object... args) throws Exception {
        Env env = call.env;
        List<Integer> tasks = env.search("todo.task", Query.of().domain(
                List.of(List.of("project_id", "in", call.ids))));
        if (!tasks.isEmpty()) env.write("todo.task", tasks, Map.of("active", false));
        return Boolean.TRUE;
    }

    /** Moves the due date forward by a bounded number of days from today or the current due date. */
    private Object actionPostpone(Call call, Object... args) throws Exception {
        int days = days(args.length > 0 ? args[0] : null);
        Env env = call.env;
        String base = null;
        if (!call.ids.isEmpty()) {
            Object current = env.read("todo.task", call.ids.get(0), "due_date");
            base = current == null ? null : String.valueOf(current);
        }
        LocalDate from = (base == null || base.isBlank()) ? LocalDate.now() : LocalDate.parse(base);
        String next = from.plusDays(days).toString();
        env.write("todo.task", call.ids, Map.of("due_date", next));
        return next;
    }

    /** Raises priority to high for active overdue tasks that are not yet high priority. */
    private Object actionEscalateOverdue(Call call, Object... args) throws Exception {
        Env env = call.env;
        String today = LocalDate.now().toString();
        List<Object> domain = List.of("&", "&",
                List.of("active", "=", true), List.of("due_date", "<", today),
                "&", List.of("state", "in", List.of("todo", "in_progress")),
                List.of("priority", "in", List.of("low", "normal")));
        List<Map<String, Object>> rows = env.searchRead("todo.task", Query.of().domain(domain),
                List.of("id", "priority"));
        List<Integer> ids = new ArrayList<>();
        for (Map<String, Object> row : rows) ids.add(((Number) row.get("id")).intValue());
        if (!ids.isEmpty()) env.write("todo.task", ids, Map.of("priority", "high"));
        return ids.size();
    }

    private static int days(Object raw) {
        if (raw == null) throw new IllegalArgumentException("days is required");
        int days;
        try {
            days = Integer.parseInt(String.valueOf(raw));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("days must be an integer");
        }
        if (days < 1 || days > 365)
            throw new IllegalArgumentException("days must be between 1 and 365");
        return days;
    }
}
