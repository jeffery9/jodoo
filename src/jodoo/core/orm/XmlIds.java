package jodoo.core.orm;

import jodoo.core.meta.Model;
import jodoo.core.expr.Values;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Odoo external identifiers (ir.model.data / xmlid). An xmlid is a stable,
 * module-qualified reference {@code module.name} to a {@code (model, res_id)}
 * record; {@code __main__} is the module for custom (non-module) identifiers.
 *
 * All state lives in ordinary {@code ir.model.data} records, so lookups,
 * undo-log transactions and generation pinning follow the same rules as ORM data.
 */
public final class XmlIds {
    public static final String MODEL = "ir.model.data";
    public static final String MAIN_MODULE = "__main__";
    private static final Pattern MODULE_NAME = Pattern.compile("(?:__main__|[a-z][a-z0-9_]*)");
    private static final Pattern XML_NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]*");

    public record Ref(int rowId, String module, String name, String model, int resId, boolean noupdate) {
        public String completeName() { return module + "." + name; }
        public String reference() { return model + "," + resId; }
        public RecordSet recordSet(Env env) { return RecordSet.browse(env, model, List.of(resId)); }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", rowId);
            out.put("module", module);
            out.put("name", name);
            out.put("complete_name", completeName());
            out.put("model", model);
            out.put("res_id", resId);
            out.put("reference", reference());
            out.put("noupdate", noupdate);
            return out;
        }
    }

    private XmlIds() {}

    /** Verifies that the ir.model.data model is present in the pinned Registry. */
    public static void requireModel(Env env) {
        if (env.reg.model(MODEL) == null)
            throw new IllegalArgumentException(MODEL + " is not registered; use RegistryPresets.withMetaModels");
    }

    /** Splits {@code module.name}; bare names resolve to {@code __main__}. */
    public static String[] split(String completeName) {
        if (completeName == null || completeName.isBlank())
            throw new IllegalArgumentException("empty external ID");
        String module, name;
        int dot = completeName.indexOf('.');
        if (dot < 0) {
            module = MAIN_MODULE;
            name = completeName;
        } else {
            module = completeName.substring(0, dot);
            name = completeName.substring(dot + 1);
        }
        if (!MODULE_NAME.matcher(module).matches())
            throw new IllegalArgumentException("invalid xmlid module: " + module);
        if (!XML_NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid xmlid name: " + name);
        return new String[]{module, name};
    }

    /** Looks up an xmlid row without requiring the target record to still exist. */
    public static Ref find(Env env, String completeName) {
        requireModel(env);
        String[] key = split(completeName);
        List<Map<String, Object>> rows = env.searchRead(MODEL,
                List.of("&", List.of("module", "=", key[0]), List.of("name", "=", key[1])), List.of());
        if (rows.isEmpty()) return null;
        return fromRow(rows.get(0));
    }

    /** Odoo {@code env.ref}: resolves an xmlid and verifies the target record exists. */
    public static Ref ref(Env env, String completeName) {
        Ref r = find(env, completeName);
        if (r == null) throw new IllegalArgumentException("external ID not found: " + completeName);
        if (env.store.get(r.model(), r.resId()) == null)
            throw new IllegalArgumentException("external ID points to missing record: " + completeName);
        return r;
    }

    /** Odoo {@code ir.model.data.xmlid_to_res_id}. */
    public static int refId(Env env, String completeName) {
        return ref(env, completeName).resId();
    }

    /** Odoo {@code ir.model.data.xmlid_to_res_model_res_id} / {@code get_object_reference}. */
    public static List<Object> objectReference(Env env, String completeName) {
        Ref r = ref(env, completeName);
        return List.of(r.model(), r.resId());
    }

    /** Reverse lookup: Odoo {@code ir.model.data.get_xml_id}, preferring module xmlids. */
    public static String externalId(Env env, String model, int resId) {
        requireModel(env);
        List<Ref> refs = env.searchRead(MODEL,
                List.of(List.of("model", "=", model), List.of("res_id", "=", resId)),
                List.of("module", "name", "model", "res_id")).stream()
                .map(XmlIds::fromRow).sorted(java.util.Comparator.comparing(Ref::completeName)).toList();
        for (Ref r : refs)
            if (!MAIN_MODULE.equals(r.module())) return r.completeName();
        return refs.isEmpty() ? null : refs.get(0).completeName();
    }

    public static List<Ref> all(Env env) {
        requireModel(env);
        List<Ref> out = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(MODEL, List.of(),
                List.of("module", "name", "model", "res_id", "noupdate")))
            out.add(fromRow(row));
        out.sort(Comparator.comparing(Ref::completeName));
        return out;
    }

    /** Registers or updates an external ID (Odoo {@code ir.model.data._update_xmlids}). */
    public static Ref register(Env env, String completeName, String model,
                               int resId, boolean noupdate) throws Exception {
        String[] key = split(completeName);
        return register(env, key[0], key[1], model, resId, noupdate);
    }

    public static Ref register(Env env, String module, String name, String model,
                               int resId, boolean noupdate) throws Exception {
        requireModel(env);
        if (!MODULE_NAME.matcher(module == null ? "" : module).matches())
            throw new IllegalArgumentException("invalid xmlid module: " + module);
        if (name == null || !XML_NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid xmlid name: " + name);
        Model target = env.reg.model(model);
        if (target == null || target.abstractModel)
            throw new IllegalArgumentException("invalid xmlid target model: " + model);
        if (resId <= 0 || env.store.get(model, resId) == null)
            throw new IllegalArgumentException("missing xmlid target record: " + model + "#" + resId);

        String now = Instant.now().toString();
        List<Map<String, Object>> rows = env.searchRead(MODEL,
                List.of("&", List.of("module", "=", module), List.of("name", "=", name)), List.of());
        if (rows.isEmpty()) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("module", module);
            vals.put("name", name);
            vals.put("model", model);
            vals.put("res_id", resId);
            vals.put("noupdate", noupdate);
            vals.put("date_init", now);
            vals.put("date_update", now);
            int id = env.create(MODEL, vals);
            return byId(env, id);
        }
        Map<String, Object> row = rows.get(0);
        int id = ((Number) row.get("id")).intValue();
        boolean existingNoupdate = Values.bool(row.get("noupdate"));
        boolean changed = !model.equals(str(row.get("model")))
                || resId != ((Number) row.get("res_id")).intValue();
        if (changed && existingNoupdate)
            throw new IllegalStateException("external ID is noupdate: " + module + "." + name);
        Map<String, Object> vals = new LinkedHashMap<>();
        if (changed) {
            vals.put("model", model);
            vals.put("res_id", resId);
            vals.put("date_update", now);
        }
        if (noupdate && !existingNoupdate) vals.put("noupdate", true);
        if (!vals.isEmpty()) env.write(MODEL, List.of(id), vals);
        return byId(env, id);
    }

    /** Validates a direct write to ir.model.data rows (uniqueness, target, noupdate). */
    public static void validateWrite(Env env, List<Integer> ids, Map<String, Object> vals) {
        requireModel(env);
        for (int id : ids) {
            Map<String, Object> row = env.store.get(MODEL, id);
            if (row == null) throw new IllegalArgumentException("missing ir.model.data row #" + id);
            String module = vals.containsKey("module") ? str(vals.get("module")) : str(row.get("module"));
            String name = vals.containsKey("name") ? str(vals.get("name")) : str(row.get("name"));
            String model = vals.containsKey("model") ? str(vals.get("model")) : str(row.get("model"));
            int resId = vals.containsKey("res_id")
                    ? ((Number) vals.get("res_id")).intValue()
                    : ((Number) row.get("res_id")).intValue();
            if (!MODULE_NAME.matcher(module == null ? "" : module).matches())
                throw new IllegalArgumentException("invalid xmlid module: " + module);
            if (name == null || !XML_NAME.matcher(name).matches())
                throw new IllegalArgumentException("invalid xmlid name: " + name);
            Model target = env.reg.model(model);
            if (target == null || target.abstractModel)
                throw new IllegalArgumentException("invalid xmlid target model: " + model);
            if (resId <= 0 || env.store.get(model, resId) == null)
                throw new IllegalArgumentException("missing xmlid target record: " + model + "#" + resId);
            boolean retargeted = !model.equals(str(row.get("model")))
                    || resId != ((Number) row.get("res_id")).intValue();
            if (retargeted && Values.bool(row.get("noupdate")))
                throw new IllegalStateException("external ID is noupdate: " + module + "." + name);
            if (!module.equals(str(row.get("module"))) || !name.equals(str(row.get("name")))) {
                List<Map<String, Object>> conflicts = env.searchRead(MODEL,
                        List.of("&", List.of("module", "=", module), List.of("name", "=", name)), List.of());
                if (!conflicts.isEmpty() && ((Number) conflicts.get(0).get("id")).intValue() != id)
                    throw new IllegalArgumentException("duplicate external ID: " + module + "." + name);
            }
        }
    }

    /** Removes one external ID; returns whether it existed. */
    public static boolean unlink(Env env, String completeName) throws Exception {
        requireModel(env);
        String[] key = split(completeName);
        List<Map<String, Object>> rows = env.searchRead(MODEL,
                List.of("&", List.of("module", "=", key[0]), List.of("name", "=", key[1])), List.of());
        if (rows.isEmpty()) return false;
        env.unlink(MODEL, List.of(((Number) rows.get(0).get("id")).intValue()));
        return true;
    }

    /** Removes every external ID pointing to a record (used before unlinking it). */
    public static int forget(Env env, String model, int resId) throws Exception {
        requireModel(env);
        List<Integer> ids = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(MODEL, List.of(), List.of()))
            if (model.equals(str(row.get("model")))
                    && resId == ((Number) row.get("res_id")).intValue())
                ids.add(((Number) row.get("id")).intValue());
        if (!ids.isEmpty()) env.unlink(MODEL, ids);
        return ids.size();
    }

    private static Ref byId(Env env, int id) {
        Map<String, Object> row = env.store.get(MODEL, id);
        if (row == null) throw new IllegalStateException("missing ir.model.data row #" + id);
        return fromRow(row);
    }

    private static Ref fromRow(Map<String, Object> row) {
        return new Ref(((Number) row.get("id")).intValue(), str(row.get("module")),
                str(row.get("name")), str(row.get("model")),
                ((Number) row.get("res_id")).intValue(), Values.bool(row.get("noupdate")));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
