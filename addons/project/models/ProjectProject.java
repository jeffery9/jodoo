package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Projects declared through the JDM developer model API. */
public class ProjectProject extends Record<ProjectProject> {
    public static final String _name = "project.project";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .label("Project")
            .required();
    public static final Field<String> code = fields.Char()
            .label("Code");
    public static final Field<String> description = fields.Text()
            .label("Description");
    public static final Field<String> state = fields.Selection("draft", "in_progress", "done", "cancelled")
            .label("Status")
            .defaultValue("draft");
    public static final Field<String> priority = fields.Selection("low", "normal", "high")
            .label("Priority")
            .defaultValue("normal");
    public static final Field<String> date_start = fields.Date()
            .label("Start Date");
    public static final Field<String> date_end = fields.Date()
            .label("End Date");
    public static final Field<Double> budget = fields.Float()
            .label("Budget")
            .defaultValue(0.0d);
    public static final Field<Integer> manager_id = fields.Many2one(ProjectResource.class)
            .label("Manager");
    public static final Field<Integer> color = fields.Integer()
            .label("Color")
            .defaultValue(0);
    public static final Field<Boolean> active = fields.Boolean()
            .label("Active")
            .defaultValue(true);
    public static final Field<Integer> calendar_id = fields.Many2one("resource.calendar")
            .label("Schedule Calendar");
    public static final Field<String> deadline = fields.Date()
            .label("Deadline");
    public static final Field<String> resource_policy = fields
            .Selection("none", "leveling", "smoothing").label("Resource Policy")
            .defaultValue("none");

    @Constraint({"date_start", "date_end", "deadline"})
    public void _check_schedule_bounds() {
        String start = get(date_start);
        String end = get(date_end);
        String deadlineDate = get(deadline);
        if (start != null && end != null && end.compareTo(start) < 0)
            throw new IllegalArgumentException("date_end cannot be before date_start");
        if (start != null && deadlineDate != null && deadlineDate.compareTo(start) < 0)
            throw new IllegalArgumentException("deadline cannot be before date_start");
        if (end != null && deadlineDate != null && deadlineDate.compareTo(end) < 0)
            throw new IllegalArgumentException("deadline cannot be before date_end");
    }

    /** Archives every task belonging to the selected projects. */
    public boolean action_archive_tasks() throws Exception {
        if (ids().isEmpty()) return Boolean.TRUE;
        List<Integer> tasks = env().search("project.task", Query.of().domain(
                List.of(List.of("project_id", "in", ids()))));
        if (!tasks.isEmpty()) env().write("project.task", tasks, Map.of("active", false));
        return Boolean.TRUE;
    }

    public boolean action_start() throws Exception {
        for (int id : ids())
            if ("done".equals(env().read("project.project", id, "state")))
                throw new IllegalArgumentException("completed project cannot be started");
        return setState("in_progress");
    }

    public boolean action_complete() throws Exception {
        for (int id : ids()) {
            String state = String.valueOf(env().read("project.project", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled project cannot be completed");
            int open = env().search("project.task", Query.of().domain(List.of(
                    List.of("project_id", "=", id),
                    List.of("active", "=", true),
                    List.of("state", "not in", List.of("done", "cancelled"))))).size();
            if (open > 0) throw new IllegalArgumentException("project has open tasks");
        }
        return setState("done");
    }

    public boolean action_cancel() throws Exception {
        for (int id : ids())
            if ("done".equals(env().read("project.project", id, "state")))
                throw new IllegalArgumentException("completed project cannot be cancelled");
        return setState("cancelled");
    }

    public boolean action_reset() throws Exception {
        return setState("draft");
    }

    /** Summarises project tasks, allocations and hours for progress reviews. */
    public Map<String, Object> project_summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (ids().isEmpty()) {
            out.put("tasks_by_state", List.of());
            out.put("assignments_by_state", List.of());
            out.put("planned_hours", 0.0);
            out.put("effective_hours", 0.0);
            out.put("allocated_hours", 0.0);
            return out;
        }
        List<Map<String, Object>> taskRows = env().searchRead("project.task",
                Query.of().domain(List.of(List.of("project_id", "in", ids()))),
                List.of("state", "planned_hours", "effective_hours"));
        List<Map<String, Object>> assignmentRows = env().searchRead("project.assignment",
                Query.of().domain(List.of(List.of("project_id", "in", ids()))),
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
        out.put("tasks_by_state", env().readGroup("project.task",
                Query.of().domain(List.of(List.of("project_id", "in", ids()))),
                List.of("state"), List.of()));
        out.put("assignments_by_state", env().readGroup("project.assignment",
                Query.of().domain(List.of(List.of("project_id", "in", ids()))),
                List.of("state"), List.of()));
        out.put("planned_hours", planned);
        out.put("effective_hours", effective);
        out.put("allocated_hours", allocated);
        return out;
    }

    private boolean setState(String state) throws Exception {
        write(Map.of("state", state));
        return Boolean.TRUE;
    }

    /** Resolves resource overloads by shifting tasks; may extend the project finish date. */
    public Map<String, Object> action_level_resources() throws Exception {
        return ProjectScheduleService.level(env(), ids().get(0)).toMap();
    }

    /** Resolves resource overloads within positive float; critical path stays unchanged. */
    public Map<String, Object> action_smooth_resources() throws Exception {
        return ProjectScheduleService.smooth(env(), ids().get(0)).toMap();
    }
}
