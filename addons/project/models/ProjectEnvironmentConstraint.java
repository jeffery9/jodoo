package jodoo.addons.project.models;

import jodoo.core.model.Constraint;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Date-bounded enterprise environmental factor blackout window. */
public class ProjectEnvironmentConstraint extends Record<ProjectEnvironmentConstraint> {
    public static final String _name = "project.environment.constraint";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<Integer> project_id = fields.Many2one(ProjectProject.class)
            .label("Project").ondelete(OnDelete.CASCADE);
    public static final Field<String> date_start = fields.Date().label("Start Date").required();
    public static final Field<String> date_end = fields.Date().label("End Date").required();
    public static final Field<String> kind = fields
            .Selection("regulatory", "organizational", "market").label("Kind")
            .required().defaultValue("regulatory");
    public static final Field<String> description = fields.Text().label("Description");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"date_start", "date_end"})
    public void _check_window() {
        String start = get(date_start);
        String end = get(date_end);
        if (start == null || end == null || end.compareTo(start) < 0)
            throw new IllegalArgumentException("date_end cannot be before date_start");
    }

    public int create(Map<String, Object> vals) throws Exception {
        return ((Number) invokeSuper(new LinkedHashMap<>(vals))).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        return Boolean.TRUE.equals(invokeSuper(ids, new LinkedHashMap<>(vals)));
    }
}
