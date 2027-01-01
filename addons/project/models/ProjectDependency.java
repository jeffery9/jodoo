package jodoo.addons.project.models;

import jodoo.core.expr.Values;
import jodoo.core.model.Constraint;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dependency edge between two tasks, carrying PMP enforcement, origin and lead/lag. */
public class ProjectDependency extends Record<ProjectDependency> {
    public static final String _name = "project.task.dependency";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<Integer> predecessor_id = fields.Many2one(ProjectTask.class)
            .label("Predecessor").required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> successor_id = fields.Many2one(ProjectTask.class)
            .label("Successor").required().ondelete(OnDelete.CASCADE);
    public static final Field<String> enforcement = fields
            .Selection("mandatory", "discretionary").label("Enforcement")
            .required().defaultValue("mandatory");
    public static final Field<String> origin = fields.Selection("internal", "external")
            .label("Origin").required().defaultValue("internal");
    public static final Field<String> relation_type = fields.Selection("FS", "SS", "FF", "SF")
            .label("Relation Type").required().defaultValue("FS");
    public static final Field<Integer> lag_days = fields.Integer().label("Lag Days").defaultValue(0);
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"predecessor_id", "successor_id", "lag_days"})
    public void _check_dependency() {
        Integer predecessor = get(predecessor_id);
        Integer successor = get(successor_id);
        if (predecessor == null || successor == null)
            throw new IllegalArgumentException("predecessor and successor are required");
        if (predecessor.equals(successor))
            throw new IllegalArgumentException("task cannot depend on itself");
        Integer lag = get(lag_days);
        if (lag != null && (lag < -365 || lag > 365))
            throw new IllegalArgumentException("lag_days must be between -365 and 365");
    }

    /** CRUD override: rejects self-loops, duplicate active edges and inactive task endpoints. */
    public int create(Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        validateEdge(env(), vals);
        return ((Number) invokeSuper(vals)).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        vals = new LinkedHashMap<>(vals);
        for (int id : ids) {
            Map<String, Object> merged = new LinkedHashMap<>();
            merged.put("predecessor_id", env().read("project.task.dependency", id, "predecessor_id"));
            merged.put("successor_id", env().read("project.task.dependency", id, "successor_id"));
            merged.put("relation_type", env().read("project.task.dependency", id, "relation_type"));
            merged.put("active", env().read("project.task.dependency", id, "active"));
            merged.putAll(vals);
            validateEdge(env(), merged, id);
        }
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    @SuppressWarnings("unchecked")
    private static void validateEdge(Env env, Map<String, Object> vals, Integer... exclude)
            throws Exception {
        Object predecessor = vals.get("predecessor_id");
        Object successor = vals.get("successor_id");
        if (predecessor == null || successor == null)
            throw new IllegalArgumentException("predecessor and successor are required");
        int from = ProjectModels.relationId(predecessor, "predecessor_id");
        int to = ProjectModels.relationId(successor, "successor_id");
        if (from == to) throw new IllegalArgumentException("task cannot depend on itself");
        if (Boolean.FALSE.equals(env.read("project.task", from, "active"))
                || Boolean.FALSE.equals(env.read("project.task", to, "active")))
            throw new IllegalArgumentException("inactive task cannot be a dependency endpoint");
        if (Boolean.FALSE.equals(vals.get("active"))) return;
        Object relation = vals.get("relation_type");
        if (relation == null) relation = "FS";
        List<Object> domain = List.of("&", "&", "&",
                List.of("predecessor_id", "=", from),
                List.of("successor_id", "=", to),
                List.of("relation_type", "=", String.valueOf(relation)),
                List.of("active", "=", true));
        List<Map<String, Object>> rows = env.searchRead("project.task.dependency",
                jodoo.core.orm.Query.of().domain(domain), List.of("id"));
        for (Map<String, Object> row : rows) {
            int existing = (int) Values.num(row.get("id"));
            if (exclude.length == 0 || exclude[0] == null || existing != exclude[0])
                throw new IllegalArgumentException("duplicate active dependency");
        }
    }
}
