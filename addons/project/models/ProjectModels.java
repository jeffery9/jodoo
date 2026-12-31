package jodoo.addons.project.models;

import jodoo.core.meta.Call;
import jodoo.core.meta.CallContext;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.res.ResourceCalendarService;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java implementation of the {@code project} addon project management and
 * service resource models, fields and method layers, corresponding to Odoo's
 * {@code models/*.py} directory.
 *
 * <p>Declared under {@code code} in {@code manifest.toml}; compiled into the
 * classpath by the build scripts and wired into the Registry through the
 * ordinary {@code ModuleManager} lifecycle.</p>
 */
public final class ProjectModels implements AddonCode {
    @Override
    public String addon() { return "project"; }

    /** Model definitions and typed fields, equivalent to Odoo Python model classes. */
    @Override
    public List<ModelSpec> models() {
        return List.of(
                new ModelSpec("project.service", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Service").required(true).build(),
                        FieldDef.of("code", FieldType.CHAR).label("Code").build(),
                        FieldDef.of("category", FieldType.SELECTION).label("Category")
                                .selection("consulting", "implementation", "support",
                                        "maintenance", "training")
                                .selectionLabel("consulting", "Consulting")
                                .selectionLabel("implementation", "Implementation")
                                .selectionLabel("support", "Support")
                                .selectionLabel("maintenance", "Maintenance")
                                .selectionLabel("training", "Training")
                                .defaultValue("consulting").build(),
                        FieldDef.of("unit", FieldType.SELECTION).label("Billing Unit")
                                .selection("hour", "day", "fixed")
                                .selectionLabel("hour", "Hour")
                                .selectionLabel("day", "Day")
                                .selectionLabel("fixed", "Fixed")
                                .defaultValue("hour").build(),
                        FieldDef.of("rate", FieldType.FLOAT).label("Rate")
                                .defaultValue(0.0).build(),
                        FieldDef.of("billable", FieldType.BOOLEAN).label("Billable")
                                .defaultValue(true).build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active")
                                .defaultValue(true).build())),
                new ModelSpec("project.resource", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Resource").required(true).build(),
                        FieldDef.of("code", FieldType.CHAR).label("Code").build(),
                        FieldDef.of("resource_type", FieldType.SELECTION).label("Resource Type")
                                .selection("human", "equipment", "facility")
                                .selectionLabel("human", "Human")
                                .selectionLabel("equipment", "Equipment")
                                .selectionLabel("facility", "Facility")
                                .defaultValue("human").build(),
                        FieldDef.of("capacity", FieldType.FLOAT).label("Daily Capacity")
                                .defaultValue(8.0).build(),
                        FieldDef.of("calendar_id", FieldType.MANY2ONE).label("Working Calendar")
                                .comodel(ResourceCalendarService.CALENDAR).ondelete("set_null").build(),
                        FieldDef.of("resource_id", FieldType.MANY2ONE).label("Canonical Resource")
                                .comodel(ResourceCalendarService.RESOURCE).ondelete("set_null").build(),
                        FieldDef.of("cost_rate", FieldType.FLOAT).label("Cost Rate")
                                .defaultValue(0.0).build(),
                        FieldDef.of("service_ids", FieldType.MANY2MANY).label("Services")
                                .comodel("project.service").build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active")
                                .defaultValue(true).build())),
                new ModelSpec("project.project", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Project").required(true).build(),
                        FieldDef.of("code", FieldType.CHAR).label("Code").build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("state", FieldType.SELECTION).label("Status")
                                .selection("draft", "in_progress", "done", "cancelled")
                                .selectionLabel("draft", "Draft")
                                .selectionLabel("in_progress", "In Progress")
                                .selectionLabel("done", "Done")
                                .selectionLabel("cancelled", "Cancelled")
                                .defaultValue("draft").build(),
                        FieldDef.of("priority", FieldType.SELECTION).label("Priority")
                                .selection("low", "normal", "high")
                                .selectionLabel("low", "Low")
                                .selectionLabel("normal", "Normal")
                                .selectionLabel("high", "High")
                                .defaultValue("normal").build(),
                        FieldDef.of("date_start", FieldType.DATE).label("Start Date").build(),
                        FieldDef.of("date_end", FieldType.DATE).label("End Date").build(),
                        FieldDef.of("budget", FieldType.FLOAT).label("Budget")
                                .defaultValue(0.0).build(),
                        FieldDef.of("manager_id", FieldType.MANY2ONE).label("Manager")
                                .comodel("project.resource").ondelete("set_null").build(),
                        FieldDef.of("color", FieldType.INTEGER).label("Color").defaultValue(0).build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active")
                                .defaultValue(true).build())),
                new ModelSpec("project.task", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Task").required(true).build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build(),
                        FieldDef.of("state", FieldType.SELECTION).label("Status")
                                .selection("todo", "in_progress", "done", "cancelled")
                                .selectionLabel("todo", "To Do")
                                .selectionLabel("in_progress", "In Progress")
                                .selectionLabel("done", "Done")
                                .selectionLabel("cancelled", "Cancelled")
                                .defaultValue("todo").build(),
                        FieldDef.of("priority", FieldType.SELECTION).label("Priority")
                                .selection("low", "normal", "high")
                                .selectionLabel("low", "Low")
                                .selectionLabel("normal", "Normal")
                                .selectionLabel("high", "High")
                                .defaultValue("normal").build(),
                        FieldDef.of("due_date", FieldType.DATE).label("Due Date").build(),
                        FieldDef.of("is_starred", FieldType.BOOLEAN).label("Starred")
                                .defaultValue(false).build(),
                        FieldDef.of("active", FieldType.BOOLEAN).label("Active")
                                .defaultValue(true).build(),
                        FieldDef.of("sequence", FieldType.INTEGER).label("Sequence")
                                .defaultValue(10).build(),
                        FieldDef.of("project_id", FieldType.MANY2ONE).label("Project")
                                .comodel("project.project").ondelete("set_null").build(),
                        FieldDef.of("service_id", FieldType.MANY2ONE).label("Service")
                                .comodel("project.service").ondelete("set_null").build(),
                        FieldDef.of("planned_hours", FieldType.FLOAT).label("Planned Hours")
                                .defaultValue(0.0).build(),
                        FieldDef.of("effective_hours", FieldType.FLOAT).label("Effective Hours")
                                .defaultValue(0.0).build())),
                new ModelSpec("project.assignment", "name", List.of(
                        FieldDef.of("name", FieldType.CHAR).label("Assignment").required(true).build(),
                        FieldDef.of("task_id", FieldType.MANY2ONE).label("Task")
                                .comodel("project.task").ondelete("cascade").required(true).build(),
                        FieldDef.of("project_id", FieldType.MANY2ONE).label("Project")
                                .comodel("project.project").ondelete("set_null").build(),
                        FieldDef.of("resource_id", FieldType.MANY2ONE).label("Resource")
                                .comodel("project.resource").ondelete("cascade").required(true).build(),
                        FieldDef.of("service_id", FieldType.MANY2ONE).label("Service")
                                .comodel("project.service").ondelete("set_null").build(),
                        FieldDef.of("hours", FieldType.FLOAT).label("Allocated Hours")
                                .defaultValue(8.0).build(),
                        FieldDef.of("date_start", FieldType.DATE).label("Start Date").build(),
                        FieldDef.of("date_end", FieldType.DATE).label("End Date").build(),
                        FieldDef.of("state", FieldType.SELECTION).label("Status")
                                .selection("planned", "confirmed", "done", "cancelled")
                                .selectionLabel("planned", "Planned")
                                .selectionLabel("confirmed", "Confirmed")
                                .selectionLabel("done", "Done")
                                .selectionLabel("cancelled", "Cancelled")
                                .defaultValue("planned").build(),
                        FieldDef.of("description", FieldType.TEXT).label("Description").build())));
    }

    /** Model method layers: CRUD overrides, view button actions and business methods. */
    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec("project.task", "create", this::createTask),
                new MethodSpec("project.task", "write", this::writeTask),
                new MethodSpec("project.task", "unlink", this::unlinkTask),
                new MethodSpec("project.task", "search_read", this::searchReadTasks),
                new MethodSpec("project.task", "action_start", this::actionStart),
                new MethodSpec("project.task", "action_done", this::actionDone),
                new MethodSpec("project.task", "action_cancel", this::actionCancel),
                new MethodSpec("project.task", "action_reset", this::actionReset),
                new MethodSpec("project.task", "action_toggle_star", this::actionToggleStar),
                new MethodSpec("project.task", "action_set_priority", this::actionSetPriority),
                new MethodSpec("project.task", "action_mark_high", this::actionMarkHigh),
                new MethodSpec("project.task", "action_archive", this::actionArchive),
                new MethodSpec("project.task", "action_postpone", this::actionPostpone),
                new MethodSpec("project.task", "action_escalate_overdue", this::actionEscalateOverdue),
                new MethodSpec("project.task", "board_summary", this::boardSummary),
                new MethodSpec("project.task", "action_assign_resource", this::actionAssignResource),
                new MethodSpec("project.task", "action_log_time", this::actionLogTime),
                new MethodSpec("project.project", "action_archive_tasks", this::actionArchiveTasks),
                new MethodSpec("project.project", "action_start", this::projectActionStart),
                new MethodSpec("project.project", "action_complete", this::projectActionComplete),
                new MethodSpec("project.project", "action_cancel", this::projectActionCancel),
                new MethodSpec("project.project", "action_reset", this::projectActionReset),
                new MethodSpec("project.project", "project_summary", this::projectSummary),
                new MethodSpec("project.service", "create", this::createService),
                new MethodSpec("project.service", "write", this::writeService),
                new MethodSpec("project.service", "calculate_cost", this::calculateCost),
                new MethodSpec("project.service", "action_archive", this::archiveService),
                new MethodSpec("project.service", "action_restore", this::restoreService),
                new MethodSpec("project.resource", "create", this::createResource),
                new MethodSpec("project.resource", "write", this::writeResource),
                new MethodSpec("project.resource", "action_archive", this::archiveResource),
                new MethodSpec("project.resource", "action_restore", this::restoreResource),
                new MethodSpec("project.resource", "workload_summary", this::workloadSummary),
                new MethodSpec("project.resource", "get_working_intervals", this::resourceWorkingIntervals),
                new MethodSpec("project.resource", "worked_hours", this::resourceWorkedHours),
                new MethodSpec("project.resource", "worked_days", this::resourceWorkedDays),
                new MethodSpec("project.resource", "next_working_moment", this::resourceNextWorkingMoment),
                new MethodSpec("project.resource", "schedule_end", this::resourceScheduleEnd),
                new MethodSpec("project.assignment", "create", this::createAssignment),
                new MethodSpec("project.assignment", "write", this::writeAssignment),
                new MethodSpec("project.assignment", "action_confirm", this::actionConfirmAssignment),
                new MethodSpec("project.assignment", "action_done", this::actionDoneAssignment),
                new MethodSpec("project.assignment", "action_cancel", this::actionCancelAssignment),
                new MethodSpec("project.assignment", "action_reset", this::actionResetAssignment),
                new MethodSpec("project.assignment", "action_reassign", this::actionReassignAssignment),
                new MethodSpec("project.assignment", "planned_end", this::assignmentPlannedEnd));
    }

    /** CRUD override: trims task names on create before delegating to the base ORM layer. */
    private Object createTask(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        vals.put("name", cleanName(vals.get("name")));
        return call.superWith(vals);
    }

    /** CRUD override: trims a task name on write, rejecting blank updates. */
    private Object writeTask(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        if (vals.containsKey("name")) {
            vals.put("name", cleanName(vals.get("name")));
            return call.superWith(vals);
        }
        return call.invokeSuper(args);
    }

    /** CRUD override: starred tasks are protected from deletion. */
    private Object unlinkTask(Call call, Object... args) throws Exception {
        List<Integer> ids = call.ids.isEmpty()
                ? Values.idsOf(args.length > 0 ? args[0] : null) : call.ids;
        for (int id : ids)
            if (Boolean.TRUE.equals(call.env.read("project.task", id, "is_starred")))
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
        return call.write(Map.of("state", state));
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
        CallContext env = call.env;
        for (int id : call.ids) {
            boolean starred = Boolean.TRUE.equals(env.read("project.task", id, "is_starred"));
            env.write("project.task", List.of(id), Map.of("is_starred", !starred));
        }
        return Boolean.TRUE;
    }

    private Object actionSetPriority(Call call, Object... args) throws Exception {
        Object priority = args.length > 0 ? args[0] : null;
        if (priority == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            priority = kw.get("priority");
        if (priority == null) throw new IllegalArgumentException("priority is required");
        return call.write(Map.of("priority", String.valueOf(priority)));
    }

    private Object actionMarkHigh(Call call, Object... args) throws Exception {
        return call.write(Map.of("priority", "high"));
    }

    private Object actionArchive(Call call, Object... args) throws Exception {
        return call.write(Map.of("active", false));
    }

    /** Groups active tasks by state for the board summary endpoint. */
    private Object boardSummary(Call call, Object... args) throws Exception {
        List<Map<String, Object>> groups = call.env.readGroup("project.task",
                Query.of().domain(List.of(List.of("active", "=", true))),
                List.of("state"), List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by_state", groups);
        return out;
    }

    /** Creates service resource allocations for the selected tasks, validating the resource and task state. */
    private Object actionAssignResource(Call call, Object... args) throws Exception {
        Object rawResource = args.length > 0 ? args[0] : null;
        Object rawHours = args.length > 1 ? args[1] : null;
        if (rawResource == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw) {
            rawResource = kw.get("resource_id");
            rawHours = kw.get("hours");
        }
        int resourceId = relationId(rawResource, "resource_id");
        double hours = optionalHours(rawHours, 8.0);
        CallContext env = call.env;
        Object resourceName = env.read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env.read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        if (call.ids.isEmpty()) throw new IllegalArgumentException("task is required");
        List<Integer> created = new ArrayList<>();
        for (int taskId : call.ids) {
            Object taskName = env.read("project.task", taskId, "name");
            if (taskName == null) throw new IllegalArgumentException("task not found: " + taskId);
            if ("cancelled".equals(env.read("project.task", taskId, "state")))
                throw new IllegalArgumentException("cancelled task cannot be assigned");
            if (!Boolean.TRUE.equals(env.read("project.task", taskId, "active")))
                throw new IllegalArgumentException("inactive task cannot be assigned");
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("name", taskName + " - " + resourceName);
            vals.put("task_id", taskId);
            vals.put("resource_id", resourceId);
            Integer project = optionalRelation(env.read("project.task", taskId, "project_id"));
            if (project != null) vals.put("project_id", project);
            Integer service = optionalRelation(env.read("project.task", taskId, "service_id"));
            if (service != null) vals.put("service_id", service);
            vals.put("hours", hours);
            created.add(env.create("project.assignment", vals));
        }
        return created;
    }

    /** Adds logged hours to each task's effective_hours, rejecting cancelled tasks. */
    private Object actionLogTime(Call call, Object... args) throws Exception {
        Object raw = args.length > 0 ? args[0] : null;
        if (raw == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            raw = kw.get("hours");
        double hours = positiveHours(raw);
        CallContext env = call.env;
        Double result = null;
        for (int id : call.ids) {
            if ("cancelled".equals(env.read("project.task", id, "state")))
                throw new IllegalArgumentException("cancelled task cannot log time");
            double current = Values.num(env.read("project.task", id, "effective_hours"));
            double next = round2(DecimalMath.add(current, hours));
            env.write("project.task", List.of(id), Map.of("effective_hours", next));
            result = next;
        }
        return result;
    }

    /** Archives every task belonging to the selected projects. */
    private Object actionArchiveTasks(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        if (call.ids.isEmpty()) return Boolean.TRUE;
        List<Integer> tasks = env.search("project.task", Query.of().domain(
                List.of(List.of("project_id", "in", call.ids))));
        if (!tasks.isEmpty()) env.write("project.task", tasks, Map.of("active", false));
        return Boolean.TRUE;
    }

    private Object projectActionStart(Call call, Object... args) throws Exception {
        for (int id : call.ids)
            if ("done".equals(call.env.read("project.project", id, "state")))
                throw new IllegalArgumentException("completed project cannot be started");
        return call.write(Map.of("state", "in_progress"));
    }

    private Object projectActionComplete(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        for (int id : call.ids) {
            String state = String.valueOf(env.read("project.project", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled project cannot be completed");
            int open = env.search("project.task", Query.of().domain(List.of(
                    List.of("project_id", "=", id),
                    List.of("active", "=", true),
                    List.of("state", "not in", List.of("done", "cancelled"))))).size();
            if (open > 0) throw new IllegalArgumentException("project has open tasks");
        }
        return call.write(Map.of("state", "done"));
    }

    private Object projectActionCancel(Call call, Object... args) throws Exception {
        for (int id : call.ids)
            if ("done".equals(call.env.read("project.project", id, "state")))
                throw new IllegalArgumentException("completed project cannot be cancelled");
        return call.write(Map.of("state", "cancelled"));
    }

    private Object projectActionReset(Call call, Object... args) throws Exception {
        return call.write(Map.of("state", "draft"));
    }

    /** Summarises project tasks, allocations and hours for progress reviews. */
    private Object projectSummary(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        Map<String, Object> out = new LinkedHashMap<>();
        if (call.ids.isEmpty()) {
            out.put("tasks_by_state", List.of());
            out.put("assignments_by_state", List.of());
            out.put("planned_hours", 0.0);
            out.put("effective_hours", 0.0);
            out.put("allocated_hours", 0.0);
            return out;
        }
        List<Map<String, Object>> taskRows = env.searchRead("project.task",
                Query.of().domain(List.of(List.of("project_id", "in", call.ids))),
                List.of("state", "planned_hours", "effective_hours"));
        List<Map<String, Object>> assignmentRows = env.searchRead("project.assignment",
                Query.of().domain(List.of(List.of("project_id", "in", call.ids))),
                List.of("state", "hours"));
        double planned = 0;
        double effective = 0;
        for (Map<String, Object> row : taskRows) {
            planned = DecimalMath.add(planned, Values.num(row.get("planned_hours")));
            effective = DecimalMath.add(effective, Values.num(row.get("effective_hours")));
        }
        double allocated = 0;
        for (Map<String, Object> row : assignmentRows)
            allocated = DecimalMath.add(allocated, Values.num(row.get("hours")));
        out.put("tasks_by_state", env.readGroup("project.task",
                Query.of().domain(List.of(List.of("project_id", "in", call.ids))),
                List.of("state"), List.of()));
        out.put("assignments_by_state", env.readGroup("project.assignment",
                Query.of().domain(List.of(List.of("project_id", "in", call.ids))),
                List.of("state"), List.of()));
        out.put("planned_hours", planned);
        out.put("effective_hours", effective);
        out.put("allocated_hours", allocated);
        return out;
    }

    /** CRUD override: trims service names and codes on create. */
    private Object createService(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        vals.put("name", requiredName(vals.get("name"), "service name"));
        if (vals.get("code") != null) vals.put("code", trimmed(vals.get("code")));
        return call.superWith(vals);
    }

    /** CRUD override: trims service names and codes on write, rejecting blank updates. */
    private Object writeService(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        if (vals.containsKey("name"))
            vals.put("name", requiredName(vals.get("name"), "service name"));
        if (vals.get("code") != null) vals.put("code", trimmed(vals.get("code")));
        return call.superWith(vals);
    }

    /** Computes the billable cost of the requested hours at the selected services' rates. */
    private Object calculateCost(Call call, Object... args) throws Exception {
        Object raw = args.length > 0 ? args[0] : null;
        if (raw == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            raw = kw.get("hours");
        double hours = positiveHours(raw);
        CallContext env = call.env;
        double total = 0;
        for (int id : call.ids)
            total = DecimalMath.add(total,
                    DecimalMath.multiply(Values.num(env.read("project.service", id, "rate")), hours));
        return round2(total);
    }

    private Object archiveService(Call call, Object... args) throws Exception {
        return call.write(Map.of("active", false));
    }

    private Object restoreService(Call call, Object... args) throws Exception {
        return call.write(Map.of("active", true));
    }

    /** CRUD override: trims resource names and validates capacity and cost rate on create. */
    private Object createResource(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        vals.put("name", requiredName(vals.get("name"), "resource name"));
        validatePositive(vals.get("capacity"), "capacity");
        validateNonNegative(vals.get("cost_rate"), "cost_rate");
        if (vals.get("code") != null) vals.put("code", trimmed(vals.get("code")));
        return call.superWith(vals);
    }

    /** CRUD override: validates resource name, capacity and cost rate on write. */
    private Object writeResource(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        if (vals.containsKey("name"))
            vals.put("name", requiredName(vals.get("name"), "resource name"));
        validatePositive(vals.get("capacity"), "capacity");
        validateNonNegative(vals.get("cost_rate"), "cost_rate");
        if (vals.get("code") != null) vals.put("code", trimmed(vals.get("code")));
        return call.superWith(vals);
    }

    private Object archiveResource(Call call, Object... args) throws Exception {
        return call.write(Map.of("active", false));
    }

    private Object restoreResource(Call call, Object... args) throws Exception {
        return call.write(Map.of("active", true));
    }

    /** Sums planned and confirmed allocation hours per selected resource. */
    private Object workloadSummary(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        List<Map<String, Object>> resources = new ArrayList<>();
        double total = 0;
        int count = 0;
        for (int id : call.ids) {
            List<Map<String, Object>> rows = env.searchRead("project.assignment",
                    Query.of().domain(List.of(
                            List.of("resource_id", "=", id),
                            List.of("state", "in", List.of("planned", "confirmed")))),
                    List.of("hours", "state"));
            double hours = 0;
            for (Map<String, Object> row : rows)
                hours = DecimalMath.add(hours, Values.num(row.get("hours")));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("resource_id", id);
            entry.put("resource_name", env.read("project.resource", id, "name"));
            entry.put("allocated_hours", round2(hours));
            entry.put("capacity", Values.num(env.read("project.resource", id, "capacity")));
            entry.put("assignment_count", rows.size());
            resources.add(entry);
            total = DecimalMath.add(total, hours);
            count += rows.size();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total_hours", round2(total));
        out.put("assignment_count", count);
        out.put("resources", resources);
        return out;
    }

    private static Object argOrKw(Object[] args, int index, String key) {
        if (args == null || args.length == 0) return null;
        if (args.length == 1 && args[0] instanceof Map<?, ?> kw && kw.containsKey(key)) return kw.get(key);
        if (args.length > index && args[index] != null) return args[index];
        if (args[args.length - 1] instanceof Map<?, ?> kw) return kw.get(key);
        return null;
    }

    /** Working intervals of a resource, delegated to the built-in resource calendar service. */
    private Object resourceWorkingIntervals(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("resource is required");
        java.time.LocalDateTime start = ResourceCalendarService.parseUtc(argOrKw(args, 0, "date_from"));
        java.time.LocalDateTime end = ResourceCalendarService.parseUtc(argOrKw(args, 1, "date_to"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResourceCalendarService.Interval iv : ResourceCalendarService.workingIntervalsFor(
                Env.of(call.env), "project.resource", call.ids.get(0), start, end))
            out.add(iv.toMap());
        return out;
    }

    /** Worked hours of a resource, delegated to the built-in resource calendar service. */
    private Object resourceWorkedHours(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("resource is required");
        java.time.LocalDateTime start = ResourceCalendarService.parseUtc(argOrKw(args, 0, "date_from"));
        java.time.LocalDateTime end = ResourceCalendarService.parseUtc(argOrKw(args, 1, "date_to"));
        return round2(ResourceCalendarService.workedHoursFor(
                Env.of(call.env), "project.resource", call.ids.get(0), start, end));
    }

    /** Worked days of a resource, delegated to the built-in resource calendar service. */
    private Object resourceWorkedDays(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("resource is required");
        java.time.LocalDateTime start = ResourceCalendarService.parseUtc(argOrKw(args, 0, "date_from"));
        java.time.LocalDateTime end = ResourceCalendarService.parseUtc(argOrKw(args, 1, "date_to"));
        return ResourceCalendarService.workedDaysFor(
                Env.of(call.env), "project.resource", call.ids.get(0), start, end);
    }

    /** Next working moment of a resource, delegated to the built-in resource calendar service. */
    private Object resourceNextWorkingMoment(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("resource is required");
        java.time.LocalDateTime from = ResourceCalendarService.parseUtc(argOrKw(args, 0, "date_from"));
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.nextWorkingMomentFor(
                Env.of(call.env), "project.resource", call.ids.get(0), from));
    }

    /** Date-plus-duration scheduling of a resource through its working calendar. */
    private Object resourceScheduleEnd(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("resource is required");
        java.time.LocalDateTime start = ResourceCalendarService.parseUtc(argOrKw(args, 0, "date_from"));
        Object rawMinutes = argOrKw(args, 1, "duration_minutes");
        if (rawMinutes == null) throw new IllegalArgumentException("duration_minutes is required");
        long minutes = (long) DecimalMath.round(Values.num(rawMinutes), 0);
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.scheduleEndFor(
                Env.of(call.env), "project.resource", call.ids.get(0), start, minutes));
    }

    /** Planned allocation end using the assigned resource's working calendar. */
    private Object assignmentPlannedEnd(Call call, Object... args) throws Exception {
        if (call.ids.isEmpty()) throw new IllegalArgumentException("assignment is required");
        CallContext env = call.env;
        int assignmentId = call.ids.get(0);
        Object rawStart = env.read("project.assignment", assignmentId, "date_start");
        java.time.LocalDate date = rawStart == null ? null : LocalDate.parse(String.valueOf(rawStart));
        if (date == null) throw new IllegalArgumentException("assignment date_start is required");
        int resourceId = relationId(env.read("project.assignment", assignmentId, "resource_id"),
                "resource_id");
        long minutes = ResourceCalendarService.hoursToMinutes(
                Values.num(env.read("project.assignment", assignmentId, "hours")));
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.scheduleEndFor(
                Env.of(env), "project.resource", resourceId, date.atStartOfDay(), minutes));
    }

    /** CRUD override: validates assignment relations, hours, dates and fills task derived links. */
    private Object createAssignment(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        CallContext env = call.env;
        int taskId = relationId(vals.get("task_id"), "task_id");
        int resourceId = relationId(vals.get("resource_id"), "resource_id");
        Object taskName = env.read("project.task", taskId, "name");
        if (taskName == null) throw new IllegalArgumentException("task not found: " + taskId);
        if ("cancelled".equals(env.read("project.task", taskId, "state")))
            throw new IllegalArgumentException("cancelled task cannot be assigned");
        if (!Boolean.TRUE.equals(env.read("project.task", taskId, "active")))
            throw new IllegalArgumentException("inactive task cannot be assigned");
        Object resourceName = env.read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env.read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        if (vals.get("hours") == null) vals.put("hours", 8.0);
        vals.put("hours", positiveHours(vals.get("hours")));
        if (vals.get("project_id") == null) {
            Integer project = optionalRelation(env.read("project.task", taskId, "project_id"));
            if (project != null) vals.put("project_id", project);
        }
        Integer taskService = optionalRelation(env.read("project.task", taskId, "service_id"));
        Integer givenService = optionalRelation(vals.get("service_id"));
        if (givenService == null && taskService != null) {
            vals.put("service_id", taskService);
        } else if (givenService != null && taskService != null
                && !givenService.equals(taskService)) {
            throw new IllegalArgumentException("service must match task service");
        }
        Object rawName = vals.get("name");
        if (rawName == null || trimmed(rawName).isEmpty())
            vals.put("name", taskName + " - " + resourceName);
        else
            vals.put("name", trimmed(rawName));
        validateDateRange(vals.get("date_start"), vals.get("date_end"));
        return call.superWith(vals);
    }

    /** CRUD override: validates assignment hours, names and date ranges on write. */
    private Object writeAssignment(Call call, Object... args) throws Exception {
        Map<String, Object> vals = call.vals();
        if (vals.containsKey("hours"))
            vals.put("hours", positiveHours(vals.get("hours")));
        if (vals.containsKey("name"))
            vals.put("name", requiredName(vals.get("name"), "assignment name"));
        if (vals.containsKey("date_start") || vals.containsKey("date_end")) {
            CallContext env = call.env;
            for (int id : call.ids) {
                Object start = vals.containsKey("date_start")
                        ? vals.get("date_start") : env.read("project.assignment", id, "date_start");
                Object end = vals.containsKey("date_end")
                        ? vals.get("date_end") : env.read("project.assignment", id, "date_end");
                validateDateRange(start, end);
            }
        }
        return call.superWith(vals);
    }

    private Object actionConfirmAssignment(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        for (int id : call.ids) {
            String state = String.valueOf(env.read("project.assignment", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled assignment cannot be confirmed");
            if ("done".equals(state))
                throw new IllegalArgumentException("done assignment cannot be confirmed");
        }
        return call.write(Map.of("state", "confirmed"));
    }

    /** Completes confirmed assignments and adds their hours to the linked task's effective hours. */
    private Object actionDoneAssignment(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        for (int id : call.ids) {
            String state = String.valueOf(env.read("project.assignment", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled assignment cannot be completed");
            if (!"confirmed".equals(state))
                throw new IllegalArgumentException("assignment must be confirmed before completion");
        }
        call.write(Map.of("state", "done"));
        for (int id : call.ids) {
            Integer taskId = optionalRelation(env.read("project.assignment", id, "task_id"));
            if (taskId == null) continue;
            double hours = Values.num(env.read("project.assignment", id, "hours"));
            double effective = Values.num(env.read("project.task", taskId, "effective_hours"));
            env.write("project.task", List.of(taskId),
                    Map.of("effective_hours", round2(DecimalMath.add(effective, hours))));
        }
        return Boolean.TRUE;
    }

    private Object actionCancelAssignment(Call call, Object... args) throws Exception {
        for (int id : call.ids)
            if ("done".equals(call.env.read("project.assignment", id, "state")))
                throw new IllegalArgumentException("done assignment cannot be cancelled");
        return call.write(Map.of("state", "cancelled"));
    }

    private Object actionResetAssignment(Call call, Object... args) throws Exception {
        for (int id : call.ids)
            if ("done".equals(call.env.read("project.assignment", id, "state")))
                throw new IllegalArgumentException("done assignment cannot be reset");
        return call.write(Map.of("state", "planned"));
    }

    /** Reassigns open allocations to another active service resource. */
    private Object actionReassignAssignment(Call call, Object... args) throws Exception {
        Object raw = args.length > 0 ? args[0] : null;
        if (raw == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            raw = kw.get("resource_id");
        int resourceId = relationId(raw, "resource_id");
        CallContext env = call.env;
        Object resourceName = env.read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env.read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        for (int id : call.ids) {
            String state = String.valueOf(env.read("project.assignment", id, "state"));
            if ("done".equals(state) || "cancelled".equals(state))
                throw new IllegalArgumentException("only open assignments can be reassigned");
        }
        return call.write(Map.of("resource_id", resourceId));
    }

    /** Moves the due date forward by a bounded number of days from today or the current due date. */
    private Object actionPostpone(Call call, Object... args) throws Exception {
        int days = days(args.length > 0 ? args[0] : null);
        CallContext env = call.env;
        String base = null;
        if (!call.ids.isEmpty()) {
            Object current = env.read("project.task", call.ids.get(0), "due_date");
            base = current == null ? null : String.valueOf(current);
        }
        LocalDate from = (base == null || base.isBlank()) ? LocalDate.now() : LocalDate.parse(base);
        String next = from.plusDays(days).toString();
        env.write("project.task", call.ids, Map.of("due_date", next));
        return next;
    }

    /** Raises priority to high for active overdue tasks that are not yet high priority. */
    private Object actionEscalateOverdue(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        String today = LocalDate.now().toString();
        List<Object> domain = List.of("&", "&",
                List.of("active", "=", true), List.of("due_date", "<", today),
                "&", List.of("state", "in", List.of("todo", "in_progress")),
                List.of("priority", "in", List.of("low", "normal")));
        List<Map<String, Object>> rows = env.searchRead("project.task", Query.of().domain(domain),
                List.of("id", "priority"));
        List<Integer> ids = new ArrayList<>();
        for (Map<String, Object> row : rows) ids.add(((Number) row.get("id")).intValue());
        if (!ids.isEmpty()) env.write("project.task", ids, Map.of("priority", "high"));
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

    private static String trimmed(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static String requiredName(Object raw, String label) {
        String name = trimmed(raw);
        if (name.isEmpty()) throw new IllegalArgumentException(label + " is required");
        return name;
    }

    private static double number(Object raw, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " is required");
        if (raw instanceof Number n) return n.doubleValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) throw new IllegalArgumentException(label + " is required");
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a number");
        }
    }

    private static double positiveHours(Object raw) {
        double hours = number(raw, "hours");
        if (!Double.isFinite(hours) || hours <= 0)
            throw new IllegalArgumentException("hours must be positive");
        if (hours > 8760) throw new IllegalArgumentException("hours is too large");
        return hours;
    }

    private static double optionalHours(Object raw, double fallback) {
        return raw == null ? fallback : positiveHours(raw);
    }

    private static void validatePositive(Object raw, String label) {
        if (raw == null) return;
        double value = number(raw, label);
        if (!Double.isFinite(value) || value <= 0)
            throw new IllegalArgumentException(label + " must be positive");
    }

    private static void validateNonNegative(Object raw, String label) {
        if (raw == null) return;
        double value = number(raw, label);
        if (!Double.isFinite(value) || value < 0)
            throw new IllegalArgumentException(label + " cannot be negative");
    }

    private static void validateDateRange(Object start, Object end) {
        String fromText = trimmed(start);
        String toText = trimmed(end);
        if (fromText.isEmpty() || toText.isEmpty()) return;
        LocalDate from;
        LocalDate to;
        try {
            from = LocalDate.parse(fromText);
            to = LocalDate.parse(toText);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid date range");
        }
        if (to.isBefore(from))
            throw new IllegalArgumentException("date_end cannot be before date_start");
    }

    private static double round2(double value) {
        return DecimalMath.round(value, 2);
    }

    private static int relationId(Object raw, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " is required");
        if (raw instanceof String s) {
            String text = s.trim();
            if (text.isEmpty()) throw new IllegalArgumentException(label + " is required");
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(label + " must be an integer");
            }
        }
        List<Integer> ids = Values.idsOf(raw);
        if (ids.isEmpty()) throw new IllegalArgumentException(label + " is required");
        return ids.get(0);
    }

    private static Integer optionalRelation(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String s) {
            String text = s.trim();
            if (text.isEmpty()) return null;
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        List<Integer> ids = Values.idsOf(raw);
        return ids.isEmpty() ? null : ids.get(0);
    }
}
