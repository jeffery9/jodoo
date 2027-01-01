package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Billable services declared through the JDM developer model API. */
public class ProjectService extends Record<ProjectService> {
    public static final String _name = "project.service";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .label("Service")
            .required();
    public static final Field<String> code = fields.Char()
            .label("Code");
    public static final Field<String> category = fields.Selection("consulting", "implementation", "support", "maintenance", "training")
            .label("Category")
            .defaultValue("consulting");
    public static final Field<String> unit = fields.Selection("hour", "day", "fixed")
            .label("Billing Unit")
            .defaultValue("hour");
    public static final Field<Double> rate = fields.Float()
            .label("Rate")
            .defaultValue(0.0d);
    public static final Field<Boolean> billable = fields.Boolean()
            .label("Billable")
            .defaultValue(true);
    public static final Field<String> description = fields.Text()
            .label("Description");
    public static final Field<Boolean> active = fields.Boolean()
            .label("Active")
            .defaultValue(true);

    /** CRUD override: trims service names and codes on create. */
    public int create(Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        vals.put("name", ProjectModels.requiredName(vals.get("name"), "service name"));
        if (vals.get("code") != null) vals.put("code", ProjectModels.trimmed(vals.get("code")));
        return ((Number) invokeSuper(vals)).intValue();
    }

    /** CRUD override: trims service names and codes on write, rejecting blank updates. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        if (vals.containsKey("name"))
            vals.put("name", ProjectModels.requiredName(vals.get("name"), "service name"));
        if (vals.get("code") != null) vals.put("code", ProjectModels.trimmed(vals.get("code")));
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    /** Computes the billable cost of the requested hours at the selected services' rates. */
    public double calculate_cost(Object... args) {
        double hours = ProjectModels.positiveHours(ProjectModels.argOrKw(args, 0, "hours"));
        double total = 0;
        for (int id : ids())
            total = DecimalMath.add(total,
                    DecimalMath.multiply(Values.num(env().read("project.service", id, "rate")), hours));
        return ProjectModels.round2(total);
    }

    public boolean action_archive() throws Exception {
        write(Map.of("active", false));
        return Boolean.TRUE;
    }

    public boolean action_restore() throws Exception {
        write(Map.of("active", true));
        return Boolean.TRUE;
    }
}
