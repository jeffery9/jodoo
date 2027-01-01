package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.model.Constraint;
import jodoo.core.model.Kwargs;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Project tasks declared through the JDM developer model API. */
public class ProjectTask extends Record<ProjectTask> {
    public static final String _name = "project.task";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .label("Task")
            .required();
    public static final Field<String> description = fields.Text()
            .label("Description");
    public static final Field<String> state = fields.Selection("todo", "in_progress", "done", "cancelled")
            .label("Status")
            .defaultValue("todo")
            .selectionLabel("todo", "To Do");
    public static final Field<String> priority = fields.Selection("low", "normal", "high")
            .label("Priority")
            .defaultValue("normal");
    public static final Field<String> due_date = fields.Date()
            .label("Due Date");
    public static final Field<Boolean> is_starred = fields.Boolean()
            .label("Starred")
            .defaultValue(false);
    public static final Field<Boolean> active = fields.Boolean()
            .label("Active")
            .defaultValue(true);
    public static final Field<Integer> sequence = fields.Integer()
            .label("Sequence")
            .defaultValue(10);
    public static final Field<Integer> project_id = fields.Many2one(ProjectProject.class)
            .label("Project");
    public static final Field<Integer> service_id = fields.Many2one(ProjectService.class)
            .label("Service");
    public static final Field<Double> planned_hours = fields.Float()
            .label("Planned Hours")
            .defaultValue(0.0d);
    public static final Field<Double> effective_hours = fields.Float()
            .label("Effective Hours")
            .defaultValue(0.0d);
    public static final Field<String> date_start = fields.Date()
            .label("Planned Start Date");
    public static final Field<String> date_end = fields.Date()
            .label("Planned End Date");
    public static final Field<Integer> duration_days = fields.Integer()
            .label("Duration (Working Days)");
    public static final Field<Boolean> milestone = fields.Boolean()
            .label("Milestone")
            .defaultValue(false);
    public static final Field<String> date_constraint = fields
            .Selection("none", "must_start_on", "must_finish_on",
                    "start_no_earlier_than", "start_no_later_than",
                    "finish_no_earlier_than", "finish_no_later_than")
            .label("Date Constraint")
            .defaultValue("none");
    public static final Field<String> constraint_date = fields.Date()
            .label("Constraint Date");
    public static final Field<String> schedule_mode = fields.Selection("asap", "alap")
            .label("Schedule Mode")
            .defaultValue("asap");
    public static final Field<Integer> float_total_days = fields.Integer()
            .label("Total Float (Days)");
    public static final Field<Integer> float_free_days = fields.Integer()
            .label("Free Float (Days)");
    public static final Field<Boolean> is_critical = fields.Boolean()
            .label("Critical")
            .defaultValue(false);
    public static final Field<String> schedule_state = fields
            .Selection("unscheduled", "scheduled", "constraint_violation", "resource_conflict")
            .label("Schedule State")
            .defaultValue("unscheduled");

    @Constraint({"date_start", "date_end", "duration_days", "date_constraint",
            "constraint_date", "milestone"})
    public void _check_schedule_fields() {
        String start = get(date_start);
        String end = get(date_end);
        Integer duration = get(duration_days);
        String constraint = get(date_constraint);
        String constraintDate = get(constraint_date);
        Boolean milestoneFlag = get(milestone);
        if (duration != null && (duration < 0 || duration > 3650))
            throw new IllegalArgumentException("duration_days must be between 0 and 3650");
        if (start != null && end != null && end.compareTo(start) < 0)
            throw new IllegalArgumentException("date_end cannot be before date_start");
        if (Boolean.TRUE.equals(milestoneFlag)) {
            if (start != null && end != null && !start.equals(end))
                throw new IllegalArgumentException("milestone date_start and date_end must match");
            if (duration != null && duration != 0)
                throw new IllegalArgumentException("milestone duration_days must be zero");
        } else if (duration != null && duration == 0)
            throw new IllegalArgumentException("duration_days must be positive");
        if (constraint != null && !"none".equals(constraint) && constraintDate == null)
            throw new IllegalArgumentException("constraint_date is required for " + constraint);
    }

    @Constraint({"date_start", "date_end", "date_constraint", "constraint_date", "due_date"})
    public void _check_date_bounds() throws Exception {
        for (int id : ids())
            ProjectScheduleService.validateTaskEdit(env(), id, Map.of());
    }

    /** CRUD override: trims task names on create before delegating to the base ORM layer. */
    public int create(Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        vals.put("name", ProjectModels.cleanName(vals.get("name")));
        return ((Number) invokeSuper(vals)).intValue();
    }

    /** CRUD override: trims a task name on write, rejecting blank updates. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        if (vals.containsKey("name"))
            vals.put("name", ProjectModels.cleanName(vals.get("name")));
        boolean dates = vals.containsKey("date_start") || vals.containsKey("date_end")
                || vals.containsKey("date_constraint") || vals.containsKey("constraint_date")
                || vals.containsKey("due_date");
        if (dates && ids != null)
            for (int id : ids) ProjectScheduleService.validateTaskEdit(env(), id, vals);
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    /** CRUD override: starred tasks are protected from deletion. */
    public boolean unlink(List<Integer> ids) throws Exception {
        for (int id : ids)
            if (Boolean.TRUE.equals(env().read("project.task", id, "is_starred")))
                throw new IllegalArgumentException("starred task cannot be deleted");
        return Boolean.TRUE.equals(invokeSuper(ids));
    }

    /** CRUD override: applies sequence, id as the default order when the caller omits one. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> search_read(List<Object> domain, List<String> fields,
                                                 Map<String, Object> kw) throws Exception {
        Map<String, Object> ordered = kw == null ? new LinkedHashMap<>() : new LinkedHashMap<>(kw);
        if (ordered.get("order") == null || String.valueOf(ordered.get("order")).isBlank())
            ordered.put("order", "sequence, id");
        return (List<Map<String, Object>>) invokeSuper(domain, fields, ordered);
    }

    public boolean action_start() throws Exception {
        return setState("in_progress");
    }

    /** Rejects completing a cancelled task before writing the done state. */
    public boolean action_done() throws Exception {
        if (ids().size() == 1 && "cancelled".equals(env().read("project.task", ids().get(0), "state")))
            throw new IllegalArgumentException("cancelled task cannot be completed");
        return setState("done");
    }

    public boolean action_cancel() throws Exception {
        return setState("cancelled");
    }

    public boolean action_reset() throws Exception {
        return setState("todo");
    }

    /** Toggles each record's star flag against its own current value. */
    public boolean action_toggle_star() throws Exception {
        for (int id : ids()) {
            boolean starred = Boolean.TRUE.equals(env().read("project.task", id, "is_starred"));
            env().write("project.task", List.of(id), Map.of("is_starred", !starred));
        }
        return Boolean.TRUE;
    }

    public boolean action_set_priority(Object... args) throws Exception {
        Object priority = ProjectModels.argOrKw(args, 0, "priority");
        if (priority == null) throw new IllegalArgumentException("priority is required");
        write(Map.of("priority", String.valueOf(priority)));
        return Boolean.TRUE;
    }

    public boolean action_mark_high() throws Exception {
        return setStatePriority("high");
    }

    public boolean action_archive() throws Exception {
        write(Map.of("active", false));
        return Boolean.TRUE;
    }

    /** Groups active tasks by state for the board summary endpoint. */
    public static Map<String, Object> board_summary(Env env) {
        List<Map<String, Object>> groups = env.readGroup("project.task",
                Query.of().domain(List.of(List.of("active", "=", true))),
                List.of("state"), List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by_state", groups);
        return out;
    }

    /** Creates service resource allocations for the selected tasks, validating the resource and task state. */
    public List<Integer> action_assign_resource(Object... args) throws Exception {
        Object rawResource = ProjectModels.argOrKw(args, 0, "resource_id");
        Object rawHours = ProjectModels.argOrKw(args, 1, "hours");
        int resourceId = ProjectModels.relationId(rawResource, "resource_id");
        double hours = ProjectModels.optionalHours(rawHours, 8.0);
        Object resourceName = env().read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env().read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        if (ids().isEmpty()) throw new IllegalArgumentException("task is required");
        List<Integer> created = new ArrayList<>();
        for (int taskId : ids()) {
            Object taskName = env().read("project.task", taskId, "name");
            if (taskName == null) throw new IllegalArgumentException("task not found: " + taskId);
            if ("cancelled".equals(env().read("project.task", taskId, "state")))
                throw new IllegalArgumentException("cancelled task cannot be assigned");
            if (!Boolean.TRUE.equals(env().read("project.task", taskId, "active")))
                throw new IllegalArgumentException("inactive task cannot be assigned");
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("name", taskName + " - " + resourceName);
            vals.put("task_id", taskId);
            vals.put("resource_id", resourceId);
            Integer project = ProjectModels.optionalRelation(env().read("project.task", taskId, "project_id"));
            if (project != null) vals.put("project_id", project);
            Integer service = ProjectModels.optionalRelation(env().read("project.task", taskId, "service_id"));
            if (service != null) vals.put("service_id", service);
            vals.put("hours", hours);
            created.add(env().create("project.assignment", vals));
        }
        return created;
    }

    /** Adds logged hours to each task's effective_hours, rejecting cancelled tasks. */
    public Double action_log_time(Object... args) throws Exception {
        double hours = ProjectModels.positiveHours(ProjectModels.argOrKw(args, 0, "hours"));
        Double result = null;
        for (int id : ids()) {
            if ("cancelled".equals(env().read("project.task", id, "state")))
                throw new IllegalArgumentException("cancelled task cannot log time");
            double current = Values.num(env().read("project.task", id, "effective_hours"));
            double next = ProjectModels.round2(DecimalMath.add(current, hours));
            env().write("project.task", List.of(id), Map.of("effective_hours", next));
            result = next;
        }
        return result;
    }

    /** Moves the due date forward by a bounded number of days from today or the current due date. */
    public String action_postpone(Object... args) throws Exception {
        int dayCount = ProjectModels.days(ProjectModels.argOrKw(args, 0, "days"));
        String base = null;
        if (!ids().isEmpty()) {
            Object current = env().read("project.task", ids().get(0), "due_date");
            base = current == null ? null : String.valueOf(current);
        }
        LocalDate from = (base == null || base.isBlank()) ? LocalDate.now() : LocalDate.parse(base);
        String next = from.plusDays(dayCount).toString();
        env().write("project.task", ids(), Map.of("due_date", next));
        return next;
    }

    /** Raises priority to high for active overdue tasks that are not yet high priority. */
    public static int action_escalate_overdue(Env env) throws Exception {
        String today = LocalDate.now().toString();
        List<Object> domain = List.of("&", "&",
                List.of("active", "=", true), List.of("due_date", "<", today),
                "&", List.of("state", "in", List.of("todo", "in_progress")),
                List.of("priority", "in", List.of("low", "normal")));
        List<Map<String, Object>> rows = env.searchRead("project.task", Query.of().domain(domain),
                List.of("id", "priority"));
        List<Integer> overdue = new ArrayList<>();
        for (Map<String, Object> row : rows) overdue.add(((Number) row.get("id")).intValue());
        if (!overdue.isEmpty()) env.write("project.task", overdue, Map.of("priority", "high"));
        return overdue.size();
    }

    private boolean setState(String state) throws Exception {
        write(Map.of("state", state));
        return Boolean.TRUE;
    }

    /** Dry-run validation of task constraints, critical path and resource load. */
    public static Map<String, Object> validate_schedule(Env env, List<Object> domain)
            throws Exception {
        return ProjectScheduleService.loadAndCompute(env, domain).toMap();
    }

    /** Computes and persists the schedule for the matching active tasks. */
    public static Map<String, Object> action_schedule(Env env, List<Object> domain)
            throws Exception {
        return ProjectScheduleService.apply(env, domain).toMap();
    }

    /** Read projection consumed by the Gantt view under the caller's ACLs. */
    public static Map<String, Object> gantt_data(Env env, List<Object> domain,
                                                 @Kwargs Map<String, Object> kw) throws Exception {
        return ProjectScheduleService.ganttData(env, domain, kw);
    }

    private boolean setStatePriority(String priority) throws Exception {
        write(Map.of("priority", priority));
        return Boolean.TRUE;
    }
}
