package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.model.Constraint;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded resource availability window layered on top of the resource calendar. */
public class ProjectResourceAvailability extends Record<ProjectResourceAvailability> {
    public static final String _name = "project.resource.availability";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<Integer> resource_id = fields.Many2one(ProjectResource.class)
            .label("Resource").required().ondelete(OnDelete.CASCADE);
    public static final Field<String> date_start = fields.Date().label("Start Date").required();
    public static final Field<String> date_end = fields.Date().label("End Date").required();
    public static final Field<String> availability = fields
            .Selection("available", "unavailable").label("Availability")
            .required().defaultValue("unavailable");
    public static final Field<Double> capacity_override = fields.Float()
            .label("Capacity Override");
    public static final Field<String> reason = fields.Char().label("Reason");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"date_start", "date_end", "availability", "capacity_override"})
    public void _check_availability() {
        String start = get(date_start);
        String end = get(date_end);
        if (start == null || end == null || end.compareTo(start) < 0)
            throw new IllegalArgumentException("date_end cannot be before date_start");
        Double override = get(capacity_override);
        if (override != null) {
            if (!Double.isFinite(override) || override < 0)
                throw new IllegalArgumentException("capacity_override cannot be negative");
            if ("unavailable".equals(get(availability)) && DecimalMath.round(override, 6) > 0)
                throw new IllegalArgumentException("unavailable window cannot have positive capacity");
        }
    }

    public int create(Map<String, Object> vals) throws Exception {
        return ((Number) invokeSuper(new LinkedHashMap<>(vals))).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        return Boolean.TRUE.equals(invokeSuper(ids, new LinkedHashMap<>(vals)));
    }
}
