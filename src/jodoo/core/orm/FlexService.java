package jodoo.core.orm;

import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.res.CompanyService;
import jodoo.core.store.Json;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * R32 Flex Field: immutable key-flexfield combinations, revision-bucketed
 * descriptive properties with atomic migrations, and company-dependent JSON
 * attributes. All persistence goes through {@link Env} and the generic {@link Store}.
 */
public final class FlexService {
    private static final Set<String> ALLOWED_TYPES = Set.of(
            "char", "text", "integer", "float", "boolean", "date", "selection");
    private static final String FIELD_NAME = "[a-z][a-z0-9_]*";

    public record SegmentSpec(String name, String type, boolean required,
                              String valueSet, int digits) {
        public SegmentSpec {
            validateSpec(name, type, valueSet, digits);
        }
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("type", type);
            out.put("required", required);
            if (valueSet != null) out.put("value_set", valueSet);
            if (digits >= 0) out.put("digits", digits);
            return out;
        }
        static SegmentSpec fromMap(Map<String, Object> m) {
            return new SegmentSpec(String.valueOf(m.get("name")), String.valueOf(m.get("type")),
                    Boolean.TRUE.equals(m.get("required")),
                    m.get("value_set") == null ? null : String.valueOf(m.get("value_set")),
                    m.get("digits") instanceof Number n ? n.intValue() : -1);
        }
    }

    public record AttrSpec(String name, String type, boolean required,
                           Object defaultValue, String valueSet, int digits) {
        public AttrSpec {
            validateSpec(name, type, valueSet, digits);
            if (defaultValue != null) defaultValue = coerceStatic(type, defaultValue, digits);
        }
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", name);
            out.put("type", type);
            out.put("required", required);
            if (defaultValue != null) out.put("default", defaultValue);
            if (valueSet != null) out.put("value_set", valueSet);
            if (digits >= 0) out.put("digits", digits);
            return out;
        }
        static AttrSpec fromMap(Map<String, Object> m) {
            return new AttrSpec(String.valueOf(m.get("name")), String.valueOf(m.get("type")),
                    Boolean.TRUE.equals(m.get("required")), m.get("default"),
                    m.get("value_set") == null ? null : String.valueOf(m.get("value_set")),
                    m.get("digits") instanceof Number n ? n.intValue() : -1);
        }
    }

    public record PropertiesView(int revision, String contextKey,
                                 Map<String, AttrSpec> attributes,
                                 Map<String, Object> values,
                                 Map<String, Object> tombstones) {}

    private FlexService() {}

    private static void validateSpec(String name, String type, String valueSet, int digits) {
        if (name == null || !name.matches(FIELD_NAME))
            throw new IllegalArgumentException("invalid flex field name: " + name);
        if (type == null || !ALLOWED_TYPES.contains(type.toLowerCase(Locale.ROOT)))
            throw new IllegalArgumentException("unsupported flex field type: " + type);
        if (digits < -1 || digits > 18)
            throw new IllegalArgumentException("invalid flex digits: " + digits);
    }

    /* ---------- Mechanism 1: structured Key Flexfield ---------- */

    /** Defines a new structure with revision 1 and ordered segments. */
    public static int defineStructure(Env env, String code, String name, List<SegmentSpec> segments)
            throws Exception {
        if (code == null || code.isBlank() || name == null || name.isBlank())
            throw new IllegalArgumentException("structure code and name are required");
        if (segments == null || segments.isEmpty())
            throw new IllegalArgumentException("at least one segment is required");
        Set<String> names = new LinkedHashSet<>();
        for (SegmentSpec s : segments)
            if (!names.add(s.name())) throw new IllegalArgumentException("duplicate segment: " + s.name());
        int structure = env.create(FlexDefs.STRUCTURE, Map.of("code", code, "name", name));
        return createRevision(env, structure, 1, segments);
    }

    /** Publishes a new immutable structure revision; prior revisions stay frozen. */
    public static int defineStructureRevision(Env env, String code, List<SegmentSpec> segments)
            throws Exception {
        int structure = structureId(env, code);
        int version = 1;
        for (int id : env.store.ids(FlexDefs.REVISION)) {
            Map<String, Object> row = env.store.get(FlexDefs.REVISION, id);
            if (row != null && intOf(row.get("structure_id")) == structure)
                version = Math.max(version, intOf(row.get("version")) + 1);
        }
        for (int id : env.store.ids(FlexDefs.REVISION)) {
            Map<String, Object> row = env.store.get(FlexDefs.REVISION, id);
            if (row != null && intOf(row.get("structure_id")) == structure
                    && !Boolean.TRUE.equals(row.get("frozen")))
                env.write(FlexDefs.REVISION, List.of(id), Map.of("frozen", true));
        }
        return createRevision(env, structure, version, segments);
    }

    private static int createRevision(Env env, int structure, int version,
                                      List<SegmentSpec> segments) throws Exception {
        List<Map<String, Object>> spec = new ArrayList<>();
        for (SegmentSpec s : segments) spec.add(s.toMap());
        return env.create(FlexDefs.REVISION, Map.of(
                "structure_id", structure,
                "version", version,
                "frozen", version > 1,
                "segments", Json.stringify(spec)));
    }

    public static int structureId(Env env, String code) {
        for (int id : env.store.ids(FlexDefs.STRUCTURE)) {
            Map<String, Object> row = env.store.get(FlexDefs.STRUCTURE, id);
            if (row != null && code.equals(row.get("code"))) return id;
        }
        throw new IllegalArgumentException("unknown flex structure: " + code);
    }

    public static int revisionId(Env env, String code, int version) {
        int structure = structureId(env, code);
        for (int id : env.store.ids(FlexDefs.REVISION)) {
            Map<String, Object> row = env.store.get(FlexDefs.REVISION, id);
            if (row != null && intOf(row.get("structure_id")) == structure
                    && intOf(row.get("version")) == version) return id;
        }
        throw new IllegalArgumentException("unknown flex revision: " + code + " v" + version);
    }

    /** Returns the canonical, immutable combination id for one structure revision. */
    public static int combination(Env env, String code, int version, Map<String, Object> values)
            throws Exception {
        int revision = revisionId(env, code, version);
        Map<String, Object> row = env.store.get(FlexDefs.REVISION, revision);
        List<SegmentSpec> segments = segmentSpecs(String.valueOf(row.get("segments")));
        Map<String, Object> canonical = new LinkedHashMap<>();
        for (SegmentSpec s : segments) {
            Object raw = values == null ? null : values.get(s.name());
            if (raw == null || String.valueOf(raw).isBlank()) {
                if (s.required()) throw new IllegalArgumentException("missing required segment: " + s.name());
                continue;
            }
            canonical.put(s.name(), coerce(s.type(), raw, s.valueSet(), s.digits(), env));
        }
        String key = Json.stringify(canonical);
        for (int id : env.store.ids(FlexDefs.COMBINATION)) {
            Map<String, Object> existing = env.store.get(FlexDefs.COMBINATION, id);
            if (existing != null && intOf(existing.get("revision_id")) == revision
                    && key.equals(existing.get("canonical_key"))) return id;
        }
        return env.create(FlexDefs.COMBINATION, Map.of(
                "revision_id", revision, "canonical_key", key, "segment_values", key));
    }

    public static Map<String, Object> readCombination(Env env, int combinationId) {
        Map<String, Object> row = env.store.get(FlexDefs.COMBINATION, combinationId);
        if (row == null) throw new IllegalArgumentException("unknown combination: " + combinationId);
        return Json.object(String.valueOf(row.get("segment_values")));
    }

    private static List<SegmentSpec> segmentSpecs(String json) {
        List<SegmentSpec> out = new ArrayList<>();
        for (Object o : (List<?>) Json.parse(json)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) o;
            out.add(SegmentSpec.fromMap(m));
        }
        return out;
    }

    /* ---------- Mechanism 2: container-driven revision-safe properties ---------- */

    /** Publishes a new active definition revision for one container. */
    public static int publishDefinition(Env env, String containerModel, int containerId,
                                        List<AttrSpec> attrs) throws Exception {
        List<AttrSpec> specs = validateAttributes(attrs);
        int revision = nextDefinitionRevision(env, containerModel, containerId);
        deactivateDefinitions(env, containerModel, containerId);
        return createDefinition(env, containerModel, containerId, revision, specs);
    }

    /** Writes typed values into the bucket for the active definition revision and context. */
    public static int writeProperties(Env env, String containerModel, int containerId,
                                      String childModel, int childId, String contextKey,
                                      Map<String, Object> values) throws Exception {
        int revision = activeRevision(env, containerModel, containerId);
        List<AttrSpec> specs = definitionAttributes(env, containerModel, containerId, revision);
        Map<String, Object> merged = new LinkedHashMap<>();
        int bucket = findBucket(env, containerModel, containerId, childModel, childId, revision, contextKey);
        if (bucket > 0) merged.putAll(Json.object(String.valueOf(env.store.getField(
                FlexDefs.BUCKET, bucket, "values"))));
        for (Map.Entry<String, Object> e : values.entrySet()) {
            AttrSpec spec = specByName(specs, e.getKey());
            if (spec == null)
                throw new IllegalArgumentException("unknown flex attribute: " + e.getKey());
            merged.put(spec.name(), coerce(spec.type(), e.getValue(), spec.valueSet(), spec.digits(), env));
        }
        validateRequired(specs, merged);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("values", Json.stringify(merged));
        if (bucket > 0) {
            env.write(FlexDefs.BUCKET, List.of(bucket), vals);
            return bucket;
        }
        vals.put("container_model", containerModel);
        vals.put("container_id", containerId);
        vals.put("child_model", childModel);
        vals.put("child_id", childId);
        vals.put("revision", revision);
        vals.put("context_key", contextKey == null ? "default" : contextKey);
        return env.create(FlexDefs.BUCKET, vals);
    }

    /** Reads active definition attributes merged with the matching revision/context bucket. */
    public static PropertiesView readProperties(Env env, String containerModel, int containerId,
                                                String childModel, int childId, String contextKey) {
        int revision = activeRevision(env, containerModel, containerId);
        return readPropertiesAsOf(env, containerModel, containerId, childModel, childId,
                revision, contextKey);
    }

    /** Reads an older revision/context bucket unchanged (audit and restore support). */
    public static PropertiesView readPropertiesAsOf(Env env, String containerModel, int containerId,
                                                    String childModel, int childId,
                                                    int revision, String contextKey) {
        String ctx = contextKey == null ? "default" : contextKey;
        List<AttrSpec> specs = definitionAttributes(env, containerModel, containerId, revision);
        Map<String, AttrSpec> attributes = new LinkedHashMap<>();
        Map<String, Object> defaults = new LinkedHashMap<>();
        for (AttrSpec s : specs) {
            attributes.put(s.name(), s);
            if (s.defaultValue() != null) defaults.put(s.name(), s.defaultValue());
        }
        int bucket = findBucket(env, containerModel, containerId, childModel, childId, revision, ctx);
        Map<String, Object> values = new LinkedHashMap<>(defaults);
        Map<String, Object> tombstones = new LinkedHashMap<>();
        if (bucket > 0) {
            values.putAll(Json.object(String.valueOf(env.store.getField(
                    FlexDefs.BUCKET, bucket, "values"))));
            tombstones.putAll(Json.object(String.valueOf(env.store.getField(
                    FlexDefs.BUCKET, bucket, "tombstones"))));
        }
        return new PropertiesView(revision, ctx, attributes, values, tombstones);
    }

    /** Copies a prior bucket's values into the active bucket without deleting the prior bucket. */
    public static int restoreBucket(Env env, String containerModel, int containerId,
                                    String childModel, int childId,
                                    int fromRevision, String fromContext, String toContext)
            throws Exception {
        PropertiesView prior = readPropertiesAsOf(env, containerModel, containerId,
                childModel, childId, fromRevision, fromContext);
        Map<String, AttrSpec> active = readProperties(env, containerModel, containerId,
                childModel, childId, toContext).attributes();
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : prior.values().entrySet())
            if (active.containsKey(e.getKey())) copy.put(e.getKey(), e.getValue());
        return writeProperties(env, containerModel, containerId, childModel, childId,
                toContext == null ? "default" : toContext, copy);
    }

    /* ---------- Mechanism 3: atomic definition evolution ---------- */

    /** Atomically renames, retypes and archives attributes across every active bucket. */
    public static int evolveDefinition(Env env, String containerModel, int containerId,
                                       List<AttrSpec> next, Map<String, String> renames,
                                       Map<String, String> retypes, List<String> drops)
            throws Exception {
        List<AttrSpec> specs = validateAttributes(next);
        int oldRevision = activeRevision(env, containerModel, containerId);
        List<AttrSpec> oldSpecs = definitionAttributes(env, containerModel, containerId, oldRevision);
        Map<String, String> rename = renames == null ? Map.of() : renames;
        Map<String, String> retype = retypes == null ? Map.of() : retypes;
        Set<String> drop = drops == null ? Set.of() : new LinkedHashSet<>(drops);
        for (String from : rename.keySet())
            if (specByName(oldSpecs, from) == null)
                throw new IllegalArgumentException("unknown rename source: " + from);
        for (String from : retype.keySet())
            if (specByName(oldSpecs, from) == null && !rename.containsValue(from))
                throw new IllegalArgumentException("unknown retype source: " + from);
        for (String d : drop)
            if (specByName(oldSpecs, d) == null)
                throw new IllegalArgumentException("unknown drop source: " + d);

        List<Integer> affected = new ArrayList<>();
        for (int id : env.store.ids(FlexDefs.BUCKET)) {
            Map<String, Object> row = env.store.get(FlexDefs.BUCKET, id);
            if (row != null && containerModel.equals(row.get("container_model"))
                    && intOf(row.get("container_id")) == containerId
                    && intOf(row.get("revision")) == oldRevision) affected.add(id);
        }
        // Dry-run validation before any write: failure leaves generation and buckets unchanged.
        List<Map<String, Object>> migrations = new ArrayList<>();
        for (int id : affected) {
            Map<String, Object> row = env.store.get(FlexDefs.BUCKET, id);
            migrations.add(migrateBucket(oldSpecs, specs, rename, retype, drop, row, env));
        }
        int newRevision = oldRevision + 1;
        env.inTransaction(() -> {
            for (int i = 0; i < affected.size(); i++) {
                Map<String, Object> update = migrations.get(i);
                update.put("revision", newRevision);
                env.write(FlexDefs.BUCKET, List.of(affected.get(i)), update);
            }
            deactivateDefinitions(env, containerModel, containerId);
            createDefinition(env, containerModel, containerId, newRevision, specs);
            return null;
        });
        return newRevision;
    }

    private static Map<String, Object> migrateBucket(List<AttrSpec> oldSpecs, List<AttrSpec> specs,
                                                     Map<String, String> rename,
                                                     Map<String, String> retype,
                                                     Set<String> drop,
                                                     Map<String, Object> row, Env env) {
        Map<String, Object> oldVals = Json.object(String.valueOf(row.get("values")));
        Map<String, Object> oldTombstones = Json.object(String.valueOf(row.get("tombstones")));
        Map<String, Object> nextVals = new LinkedHashMap<>();
        Map<String, Object> tombstones = new LinkedHashMap<>(oldTombstones);
        for (Map.Entry<String, Object> e : oldVals.entrySet()) {
            String name = e.getKey();
            if (drop.contains(name)) {
                tombstones.put(name, e.getValue());
                continue;
            }
            String target = rename.getOrDefault(name, name);
            AttrSpec spec = specByName(specs, target);
            if (spec == null) {
                tombstones.put(target, e.getValue());
                continue;
            }
            AttrSpec prior = specByName(oldSpecs, name);
            String type = retype.getOrDefault(name, retype.getOrDefault(target, spec.type()));
            Object raw = e.getValue();
            int digits = prior != null && prior.digits() >= 0 ? prior.digits() : spec.digits();
            nextVals.put(target, coerce(type, raw, spec.valueSet(), digits, env));
        }
        validateRequired(specs, nextVals);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("values", Json.stringify(nextVals));
        out.put("tombstones", Json.stringify(tombstones));
        return out;
    }

    /* ---------- Mechanism 4: company-dependent JSON attributes ---------- */

    /** Stores one company-specific or global (companyId 0) value. */
    public static void setCompanyValue(Env env, String model, int id, String field,
                                       int companyId, Object value) throws Exception {
        if (companyId < 0) throw new IllegalArgumentException("invalid company id: " + companyId);
        if (companyId > 0 && env.uid != Env.SUPERUSER_ID
                && !CompanyService.allowedCompanyIds(env).contains(companyId))
            throw new SecurityException("company not allowed: " + companyId);
        Object coerced = value;
        if (env.reg.model(model) != null) {
            FieldDef def = env.reg.model(model).fields.get(field);
            if (def == null || !def.companyDependent)
                throw new IllegalArgumentException("field is not company-dependent: " + model + "." + field);
        }
        int row = findCompanyRow(env, model, id, field);
        Map<String, Object> values = row > 0 ? Json.object(String.valueOf(env.store.getField(
                FlexDefs.COMPANY_VALUE, row, "values"))) : new LinkedHashMap<>();
        values.put(String.valueOf(companyId), coerced);
        if (row > 0) {
            env.write(FlexDefs.COMPANY_VALUE, List.of(row), Map.of("values", Json.stringify(values)));
        } else {
            env.create(FlexDefs.COMPANY_VALUE, Map.of("model", model, "res_id", id,
                    "field", field, "values", Json.stringify(values)));
        }
    }

    /** Resolves using allowed_company_ids priority, then the global (0) bucket. */
    public static Object companyValue(Env env, String model, int id, String field) {
        int row = findCompanyRow(env, model, id, field);
        if (row <= 0) return null;
        Map<String, Object> values = Json.object(String.valueOf(env.store.getField(
                FlexDefs.COMPANY_VALUE, row, "values")));
        for (int company : CompanyService.allowedCompanyIds(env)) {
            if (values.containsKey(String.valueOf(company))) return values.get(String.valueOf(company));
        }
        return values.get("0");
    }

    private static int findCompanyRow(Env env, String model, int id, String field) {
        for (int r : env.store.ids(FlexDefs.COMPANY_VALUE)) {
            Map<String, Object> row = env.store.get(FlexDefs.COMPANY_VALUE, r);
            if (row != null && model.equals(row.get("model")) && intOf(row.get("res_id")) == id
                    && field.equals(row.get("field"))) return r;
        }
        return 0;
    }

    /* ---------- Shared helpers ---------- */

    private static List<AttrSpec> validateAttributes(List<AttrSpec> attrs) {
        if (attrs == null || attrs.isEmpty())
            throw new IllegalArgumentException("definition requires at least one attribute");
        Set<String> names = new LinkedHashSet<>();
        for (AttrSpec a : attrs)
            if (!names.add(a.name())) throw new IllegalArgumentException("duplicate attribute: " + a.name());
        return List.copyOf(attrs);
    }

    private static int nextDefinitionRevision(Env env, String containerModel, int containerId) {
        int max = 0;
        for (int id : env.store.ids(FlexDefs.DEFINITION)) {
            Map<String, Object> row = env.store.get(FlexDefs.DEFINITION, id);
            if (row != null && containerModel.equals(row.get("model"))
                    && intOf(row.get("res_id")) == containerId)
                max = Math.max(max, intOf(row.get("revision")));
        }
        return max + 1;
    }

    private static void deactivateDefinitions(Env env, String containerModel, int containerId)
            throws Exception {
        for (int id : env.store.ids(FlexDefs.DEFINITION)) {
            Map<String, Object> row = env.store.get(FlexDefs.DEFINITION, id);
            if (row != null && containerModel.equals(row.get("model"))
                    && intOf(row.get("res_id")) == containerId
                    && Boolean.TRUE.equals(row.get("active")))
                env.write(FlexDefs.DEFINITION, List.of(id), Map.of("active", false));
        }
    }

    private static int createDefinition(Env env, String containerModel, int containerId,
                                        int revision, List<AttrSpec> specs) throws Exception {
        List<Map<String, Object>> list = new ArrayList<>();
        for (AttrSpec s : specs) list.add(s.toMap());
        return env.create(FlexDefs.DEFINITION, Map.of("model", containerModel,
                "res_id", containerId, "revision", revision,
                "active", true, "attributes", Json.stringify(list)));
    }

    public static int activeRevision(Env env, String containerModel, int containerId) {
        for (int id : env.store.ids(FlexDefs.DEFINITION)) {
            Map<String, Object> row = env.store.get(FlexDefs.DEFINITION, id);
            if (row != null && containerModel.equals(row.get("model"))
                    && intOf(row.get("res_id")) == containerId
                    && Boolean.TRUE.equals(row.get("active")))
                return intOf(row.get("revision"));
        }
        throw new IllegalArgumentException("no active flex definition for "
                + containerModel + "#" + containerId);
    }

    private static List<AttrSpec> definitionAttributes(Env env, String containerModel,
                                                       int containerId, int revision) {
        for (int id : env.store.ids(FlexDefs.DEFINITION)) {
            Map<String, Object> row = env.store.get(FlexDefs.DEFINITION, id);
            if (row != null && containerModel.equals(row.get("model"))
                    && intOf(row.get("res_id")) == containerId
                    && intOf(row.get("revision")) == revision) {
                List<AttrSpec> out = new ArrayList<>();
                for (Object o : (List<?>) Json.parse(String.valueOf(row.get("attributes")))) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) o;
                    out.add(AttrSpec.fromMap(m));
                }
                return out;
            }
        }
        throw new IllegalArgumentException("no flex definition revision " + revision
                + " for " + containerModel + "#" + containerId);
    }

    private static int findBucket(Env env, String containerModel, int containerId,
                                  String childModel, int childId, int revision, String contextKey) {
        for (int id : env.store.ids(FlexDefs.BUCKET)) {
            Map<String, Object> row = env.store.get(FlexDefs.BUCKET, id);
            if (row != null && containerModel.equals(row.get("container_model"))
                    && intOf(row.get("container_id")) == containerId
                    && childModel.equals(row.get("child_model"))
                    && intOf(row.get("child_id")) == childId
                    && intOf(row.get("revision")) == revision
                    && contextKey.equals(row.get("context_key"))) return id;
        }
        return 0;
    }

    private static AttrSpec specByName(List<AttrSpec> specs, String name) {
        for (AttrSpec s : specs) if (s.name().equals(name)) return s;
        return null;
    }

    private static void validateRequired(List<AttrSpec> specs, Map<String, Object> values) {
        for (AttrSpec s : specs)
            if (s.required() && (values.get(s.name()) == null
                    || String.valueOf(values.get(s.name())).isBlank()))
                throw new IllegalArgumentException("required flex attribute missing: " + s.name());
    }

    private static Object coerceStatic(String type, Object raw, int digits) {
        return coerce(type, raw, null, digits, null);
    }

    /** Typed whitelist coercion shared by segments and descriptive attributes. */
    private static Object coerce(String type, Object raw, String valueSet, int digits, Env env) {
        String t = type.toLowerCase(Locale.ROOT);
        Object out = switch (t) {
            case "char", "text", "selection" -> String.valueOf(raw);
            case "integer" -> {
                if (!numeric(raw)) throw new IllegalArgumentException("invalid integer: " + raw);
                yield (int) Math.rint(Values.num(raw));
            }
            case "float" -> {
                if (!numeric(raw)) throw new IllegalArgumentException("invalid float: " + raw);
                yield digits >= 0 ? Values.round(Values.num(raw), digits) : Values.num(raw);
            }
            case "boolean" -> {
                if (raw instanceof Boolean b) yield b;
                String s = String.valueOf(raw).toLowerCase(Locale.ROOT);
                if (!"true".equals(s) && !"false".equals(s) && !"1".equals(s) && !"0".equals(s))
                    throw new IllegalArgumentException("invalid boolean: " + raw);
                yield "true".equals(s) || "1".equals(s);
            }
            case "date" -> {
                try { yield LocalDate.parse(String.valueOf(raw)).toString(); }
                catch (Exception e) { throw new IllegalArgumentException("invalid date: " + raw); }
            }
            default -> throw new IllegalArgumentException("unsupported flex type: " + type);
        };
        if (valueSet != null && !valueSet.isBlank()) validateValueSet(t, out, valueSet, env);
        return out;
    }

    private static boolean numeric(Object raw) {
        if (raw instanceof Number) return true;
        if (raw instanceof String s) return s.trim().matches("-?[0-9]+(\\.[0-9]+)?");
        return false;
    }

    private static void validateValueSet(String type, Object value, String valueSet, Env env) {
        if (valueSet.startsWith("list:")) {
            for (String allowed : valueSet.substring(5).split(","))
                if (allowed.trim().equals(String.valueOf(value))) return;
            throw new IllegalArgumentException("value not in value set: " + value);
        }
        if (env == null || env.reg.model(valueSet) == null)
            throw new IllegalArgumentException("unknown flex value set: " + valueSet);
        int id;
        try { id = (int) Math.rint(Values.num(value)); }
        catch (Exception e) { throw new IllegalArgumentException("invalid comodel id: " + value); }
        if (env.store.get(valueSet, id) == null)
            throw new IllegalArgumentException("unknown " + valueSet + " record: " + id);
    }

    private static int intOf(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
