package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;
import jodoo.core.res.ResourceCalendarService;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Service resource allocations declared through the JDM developer model API. */
public class ProjectAssignment extends Record<ProjectAssignment> {
    public static final String _name = "project.assignment";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .label("Assignment")
            .required();
    public static final Field<Integer> task_id = fields.Many2one(ProjectTask.class)
            .label("Task")
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> project_id = fields.Many2one(ProjectProject.class)
            .label("Project");
    public static final Field<Integer> resource_id = fields.Many2one(ProjectResource.class)
            .label("Resource")
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> service_id = fields.Many2one(ProjectService.class)
            .label("Service");
    public static final Field<Double> hours = fields.Float()
            .label("Allocated Hours")
            .defaultValue(8.0d);
    public static final Field<String> date_start = fields.Date()
            .label("Start Date");
    public static final Field<String> date_end = fields.Date()
            .label("End Date");
    public static final Field<String> state = fields.Selection("planned", "confirmed", "done", "cancelled")
            .label("Status")
            .defaultValue("planned");
    public static final Field<String> description = fields.Text()
            .label("Description");

    /** CRUD override: validates assignment relations, hours, dates and fills task derived links. */
    public int create(Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        int taskId = ProjectModels.relationId(vals.get("task_id"), "task_id");
        int resourceId = ProjectModels.relationId(vals.get("resource_id"), "resource_id");
        Object taskName = env().read("project.task", taskId, "name");
        if (taskName == null) throw new IllegalArgumentException("task not found: " + taskId);
        if ("cancelled".equals(env().read("project.task", taskId, "state")))
            throw new IllegalArgumentException("cancelled task cannot be assigned");
        if (!Boolean.TRUE.equals(env().read("project.task", taskId, "active")))
            throw new IllegalArgumentException("inactive task cannot be assigned");
        Object resourceName = env().read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env().read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        if (vals.get("hours") == null) vals.put("hours", 8.0);
        vals.put("hours", ProjectModels.positiveHours(vals.get("hours")));
        if (vals.get("project_id") == null) {
            Integer project = ProjectModels.optionalRelation(env().read("project.task", taskId, "project_id"));
            if (project != null) vals.put("project_id", project);
        }
        Integer taskService = ProjectModels.optionalRelation(env().read("project.task", taskId, "service_id"));
        Integer givenService = ProjectModels.optionalRelation(vals.get("service_id"));
        if (givenService == null && taskService != null) {
            vals.put("service_id", taskService);
        } else if (givenService != null && taskService != null
                && !givenService.equals(taskService)) {
            throw new IllegalArgumentException("service must match task service");
        }
        Object rawName = vals.get("name");
        if (rawName == null || ProjectModels.trimmed(rawName).isEmpty())
            vals.put("name", taskName + " - " + resourceName);
        else
            vals.put("name", ProjectModels.trimmed(rawName));
        ProjectModels.validateDateRange(vals.get("date_start"), vals.get("date_end"));
        return ((Number) invokeSuper(vals)).intValue();
    }

    /** CRUD override: validates assignment hours, names and date ranges on write. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        if (vals.containsKey("hours"))
            vals.put("hours", ProjectModels.positiveHours(vals.get("hours")));
        if (vals.containsKey("name"))
            vals.put("name", ProjectModels.requiredName(vals.get("name"), "assignment name"));
        if (vals.containsKey("date_start") || vals.containsKey("date_end")) {
            for (int id : ids) {
                Object start = vals.containsKey("date_start")
                        ? vals.get("date_start") : env().read("project.assignment", id, "date_start");
                Object end = vals.containsKey("date_end")
                        ? vals.get("date_end") : env().read("project.assignment", id, "date_end");
                ProjectModels.validateDateRange(start, end);
            }
        }
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    public boolean action_confirm() throws Exception {
        for (int id : ids()) {
            String state = String.valueOf(env().read("project.assignment", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled assignment cannot be confirmed");
            if ("done".equals(state))
                throw new IllegalArgumentException("done assignment cannot be confirmed");
        }
        return setState("confirmed");
    }

    /** Completes confirmed assignments and adds their hours to the linked task's effective hours. */
    public boolean action_done() throws Exception {
        for (int id : ids()) {
            String state = String.valueOf(env().read("project.assignment", id, "state"));
            if ("cancelled".equals(state))
                throw new IllegalArgumentException("cancelled assignment cannot be completed");
            if (!"confirmed".equals(state))
                throw new IllegalArgumentException("assignment must be confirmed before completion");
        }
        setState("done");
        for (int id : ids()) {
            Integer taskId = ProjectModels.optionalRelation(env().read("project.assignment", id, "task_id"));
            if (taskId == null) continue;
            double hours = Values.num(env().read("project.assignment", id, "hours"));
            double effective = Values.num(env().read("project.task", taskId, "effective_hours"));
            env().write("project.task", List.of(taskId),
                    Map.of("effective_hours", ProjectModels.round2(DecimalMath.add(effective, hours))));
        }
        return Boolean.TRUE;
    }

    public boolean action_cancel() throws Exception {
        for (int id : ids())
            if ("done".equals(env().read("project.assignment", id, "state")))
                throw new IllegalArgumentException("done assignment cannot be cancelled");
        return setState("cancelled");
    }

    public boolean action_reset() throws Exception {
        for (int id : ids())
            if ("done".equals(env().read("project.assignment", id, "state")))
                throw new IllegalArgumentException("done assignment cannot be reset");
        return setState("planned");
    }

    /** Reassigns open allocations to another active service resource. */
    public boolean action_reassign(Object... args) throws Exception {
        int resourceId = ProjectModels.relationId(ProjectModels.argOrKw(args, 0, "resource_id"), "resource_id");
        Object resourceName = env().read("project.resource", resourceId, "name");
        if (resourceName == null) throw new IllegalArgumentException("resource not found: " + resourceId);
        if (!Boolean.TRUE.equals(env().read("project.resource", resourceId, "active")))
            throw new IllegalArgumentException("archived resource cannot be assigned");
        for (int id : ids()) {
            String state = String.valueOf(env().read("project.assignment", id, "state"));
            if ("done".equals(state) || "cancelled".equals(state))
                throw new IllegalArgumentException("only open assignments can be reassigned");
        }
        write(Map.of("resource_id", resourceId));
        return Boolean.TRUE;
    }

    /** Planned allocation end using the assigned resource's working calendar. */
    public String planned_end() throws Exception {
        if (ids().isEmpty()) throw new IllegalArgumentException("assignment is required");
        int assignmentId = ids().get(0);
        Object rawStart = env().read("project.assignment", assignmentId, "date_start");
        LocalDate date = rawStart == null ? null : LocalDate.parse(String.valueOf(rawStart));
        if (date == null) throw new IllegalArgumentException("assignment date_start is required");
        int resourceId = ProjectModels.relationId(env().read("project.assignment", assignmentId, "resource_id"),
                "resource_id");
        long minutes = ResourceCalendarService.hoursToMinutes(
                Values.num(env().read("project.assignment", assignmentId, "hours")));
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.scheduleEndFor(
                env(), "project.resource", resourceId, date.atStartOfDay(), minutes));
    }

    private boolean setState(String state) throws Exception {
        write(Map.of("state", state));
        return Boolean.TRUE;
    }
}
