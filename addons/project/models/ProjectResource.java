package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;
import jodoo.core.res.ResourceCalendarService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Service resources declared through the JDM developer model API. */
public class ProjectResource extends Record<ProjectResource> {
    public static final String _name = "project.resource";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .label("Resource")
            .required();
    public static final Field<String> code = fields.Char()
            .label("Code");
    public static final Field<String> resource_type = fields.Selection("human", "equipment", "facility")
            .label("Resource Type")
            .defaultValue("human");
    public static final Field<Double> capacity = fields.Float()
            .label("Daily Capacity")
            .defaultValue(8.0d);
    public static final Field<Integer> calendar_id = fields.Many2one("resource.calendar")
            .label("Working Calendar");
    public static final Field<Integer> resource_id = fields.Many2one("resource.resource")
            .label("Canonical Resource");
    public static final Field<Double> cost_rate = fields.Float()
            .label("Cost Rate")
            .defaultValue(0.0d);
    public static final Field<List<Integer>> service_ids = fields.Many2many(ProjectService.class)
            .label("Services");
    public static final Field<String> description = fields.Text()
            .label("Description");
    public static final Field<Boolean> active = fields.Boolean()
            .label("Active")
            .defaultValue(true);

    /** CRUD override: trims resource names and validates capacity and cost rate on create. */
    public int create(Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        vals.put("name", ProjectModels.requiredName(vals.get("name"), "resource name"));
        ProjectModels.validatePositive(vals.get("capacity"), "capacity");
        ProjectModels.validateNonNegative(vals.get("cost_rate"), "cost_rate");
        if (vals.get("code") != null) vals.put("code", ProjectModels.trimmed(vals.get("code")));
        return ((Number) invokeSuper(vals)).intValue();
    }

    /** CRUD override: validates resource name, capacity and cost rate on write. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        if (vals.containsKey("name"))
            vals.put("name", ProjectModels.requiredName(vals.get("name"), "resource name"));
        ProjectModels.validatePositive(vals.get("capacity"), "capacity");
        ProjectModels.validateNonNegative(vals.get("cost_rate"), "cost_rate");
        if (vals.get("code") != null) vals.put("code", ProjectModels.trimmed(vals.get("code")));
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    public boolean action_archive() throws Exception {
        write(Map.of("active", false));
        return Boolean.TRUE;
    }

    public boolean action_restore() throws Exception {
        write(Map.of("active", true));
        return Boolean.TRUE;
    }

    /** Sums planned and confirmed allocation hours per selected resource. */
    public Map<String, Object> workload_summary() {
        List<Map<String, Object>> resources = new ArrayList<>();
        double total = 0;
        int count = 0;
        for (int id : ids()) {
            List<Map<String, Object>> rows = env().searchRead("project.assignment",
                    Query.of().domain(List.of(
                            List.of("resource_id", "=", id),
                            List.of("state", "in", List.of("planned", "confirmed")))),
                    List.of("hours", "state"));
            double hours = 0;
            for (Map<String, Object> row : rows)
                hours = DecimalMath.add(hours, Values.num(row.get("hours")));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("resource_id", id);
            entry.put("resource_name", env().read("project.resource", id, "name"));
            entry.put("allocated_hours", ProjectModels.round2(hours));
            entry.put("capacity", Values.num(env().read("project.resource", id, "capacity")));
            entry.put("assignment_count", rows.size());
            resources.add(entry);
            total = DecimalMath.add(total, hours);
            count += rows.size();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total_hours", ProjectModels.round2(total));
        out.put("assignment_count", count);
        out.put("resources", resources);
        return out;
    }

    /** Working intervals of a resource, delegated to the built-in resource calendar service. */
    public List<Map<String, Object>> get_working_intervals(Object... args) throws Exception {
        requireResource();
        LocalDateTime start = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 0, "date_from"));
        LocalDateTime end = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 1, "date_to"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResourceCalendarService.Interval iv : ResourceCalendarService.workingIntervalsFor(
                env(), "project.resource", ids().get(0), start, end))
            out.add(iv.toMap());
        return out;
    }

    /** Worked hours of a resource, delegated to the built-in resource calendar service. */
    public double worked_hours(Object... args) throws Exception {
        requireResource();
        LocalDateTime start = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 0, "date_from"));
        LocalDateTime end = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 1, "date_to"));
        return ProjectModels.round2(ResourceCalendarService.workedHoursFor(
                env(), "project.resource", ids().get(0), start, end));
    }

    /** Worked days of a resource, delegated to the built-in resource calendar service. */
    public int worked_days(Object... args) throws Exception {
        requireResource();
        LocalDateTime start = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 0, "date_from"));
        LocalDateTime end = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 1, "date_to"));
        return ResourceCalendarService.workedDaysFor(
                env(), "project.resource", ids().get(0), start, end);
    }

    /** Next working moment of a resource, delegated to the built-in resource calendar service. */
    public String next_working_moment(Object... args) throws Exception {
        requireResource();
        LocalDateTime from = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 0, "date_from"));
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.nextWorkingMomentFor(
                env(), "project.resource", ids().get(0), from));
    }

    /** Date-plus-duration scheduling of a resource through its working calendar. */
    public String schedule_end(Object... args) throws Exception {
        requireResource();
        LocalDateTime start = ResourceCalendarService.parseUtc(ProjectModels.argOrKw(args, 0, "date_from"));
        Object rawMinutes = ProjectModels.argOrKw(args, 1, "duration_minutes");
        if (rawMinutes == null) throw new IllegalArgumentException("duration_minutes is required");
        long minutes = (long) DecimalMath.round(Values.num(rawMinutes), 0);
        return ResourceCalendarService.UTC_FORMAT.format(ResourceCalendarService.scheduleEndFor(
                env(), "project.resource", ids().get(0), start, minutes));
    }

    private void requireResource() {
        if (ids().isEmpty()) throw new IllegalArgumentException("resource is required");
    }
}
