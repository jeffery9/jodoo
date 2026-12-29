package jodoo.core.ir;

import jodoo.core.expr.Domain;
import jodoo.core.meta.FieldDef;
import jodoo.core.store.Json;
import jodoo.core.meta.Model;
import jodoo.core.expr.Values;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.res.CompanyService;
import jodoo.core.res.ResDefs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Odoo three-layer access control: model ACLs (ir.model.access), field groups
 * (FieldDef.groups / ir.model.fields.groups_id M2M and legacy groups text) and record rules (ir.rule).
 * All rule/metadata reads use an internal root Env so ACL evaluation never
 * recurses into itself and is never blocked by the caller's own permissions.
 */
public final class AclService implements AccessControl {
    private static final Pattern SINGLE_QUOTED = Pattern.compile("'([^'\\\\]*)'");
    private static final Pattern COMPANY_IDS_VAR = Pattern.compile("(?<=,\\s*)company_ids(?=\\s*[,)\\]])");
    private static final Pattern ALLOWED_COMPANY_IDS_VAR =
            Pattern.compile("(?<=,\\s*)allowed_company_ids(?=\\s*[,)\\]])");

    /** Immutable evaluation context for Odoo-style domain_force expressions. */
    public record Context(int uid, int companyId, List<Integer> companyIds, List<Integer> groupIds,
                          List<Integer> allowedCompanyIds) {
        public Context(int uid, int companyId, List<Integer> companyIds, List<Integer> groupIds) {
            this(uid, companyId, companyIds, groupIds, companyIds);
        }
    }

    /** Parses an Odoo single-quoted or JSON domain_force using the given context values. */
    public static Object parseDomain(String expr, Context ctx) {
        if (expr == null || expr.isBlank()) return List.of();
        String s = expr.trim();
        s = s.replace("user.company_id.id", String.valueOf(ctx.companyId()))
                .replace("user.company_id", String.valueOf(ctx.companyId()))
                .replace("user.id", String.valueOf(ctx.uid()))
                .replace("user.all_group_ids", Json.stringify(ctx.groupIds()));
        s = COMPANY_IDS_VAR.matcher(s).replaceAll(Matcher.quoteReplacement(Json.stringify(ctx.companyIds())));
        s = ALLOWED_COMPANY_IDS_VAR.matcher(s)
                .replaceAll(Matcher.quoteReplacement(Json.stringify(ctx.allowedCompanyIds())));
        if (s.contains("user.") || s.contains("time."))
            throw new IllegalArgumentException("unsupported domain_force expression: " + expr);
        Matcher m = SINGLE_QUOTED.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(Json.stringify(m.group(1))));
        m.appendTail(sb);
        s = sb.toString().replaceAll("\\bTrue\\b", "true")
                .replaceAll("\\bFalse\\b", "false").replaceAll("\\bNone\\b", "null");
        s = tuplesToArrays(s);
        try {
            Object parsed = Json.parse(s);
            if (!(parsed instanceof List<?> list))
                throw new IllegalArgumentException("domain_force must be a list: " + expr);
            for (Object token : list) {
                if ("&".equals(token) || "|".equals(token) || "!".equals(token)) continue;
                if (!(token instanceof Collection<?> leaf) || leaf.size() != 3)
                    throw new IllegalArgumentException("invalid domain_force term: " + token);
            }
            return parsed;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid domain_force: " + expr, e);
        }
    }

    /** Converts Odoo Python tuple parentheses outside string literals into JSON array brackets. */
    private static String tuplesToArrays(String s) {
        StringBuilder out = new StringBuilder(s.length());
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) quoted = !quoted;
            if (!quoted && c == '(') out.append('[');
            else if (!quoted && c == ')') out.append(']');
            else out.append(c);
        }
        return out.toString();
    }

    /** R35 reveal-group check: true for superuser or a member of any listed group xmlid/id. */
    public static boolean groupAllowed(Env env, List<String> groups) {
        if (groups == null || groups.isEmpty()) return false;
        if (env.uid == Env.SUPERUSER_ID) return true;
        Env root = root(env);
        Set<Integer> gids = userGroups(root, env.uid);
        Set<String> xmlIds = groupXmlIds(root, gids);
        for (String g : groups) {
            if (g.matches("\\d+")) {
                if (gids.contains(Integer.parseInt(g))) return true;
            } else if (xmlIds.contains(g)) return true;
        }
        return false;
    }

    private static Env root(Env env) { return new Env(env.reg, env.store); }

    private static boolean truth(Object v, boolean fallback) {
        return v == null ? fallback : Values.bool(v);
    }

    private static int modelRowId(Env root, String model) {
        for (int id : root.store.ids(MetaModelDefs.IR_MODEL)) {
            Map<String, Object> row = root.store.get(MetaModelDefs.IR_MODEL, id);
            if (row != null && model.equals(row.get("model"))) return id;
        }
        return 0;
    }

    private static Set<Integer> userGroups(Env root, int uid) {
        Set<Integer> out = new LinkedHashSet<>();
        Map<String, Object> user = root.store.get(ResDefs.RES_USERS, uid);
        if (user != null)
            for (int gid : Values.idsOf(user.get("group_ids"))) collectGroup(root, gid, out);
        return out;
    }

    private static void collectGroup(Env root, int gid, Set<Integer> out) {
        if (!out.add(gid)) return;
        Map<String, Object> row = root.store.get(ResDefs.RES_GROUPS, gid);
        if (row != null)
            for (int next : Values.idsOf(row.get("implied_ids"))) collectGroup(root, next, out);
    }

    private static Context context(Env root, Env env) {
        Set<Integer> groups = userGroups(root, env.uid);
        Map<String, Object> user = root.store.get(ResDefs.RES_USERS, env.uid);
        int companyId = 1;
        List<Integer> companyIds = new ArrayList<>();
        if (user != null) {
            List<Integer> ids = Values.idsOf(user.get("company_ids"));
            if (!ids.isEmpty()) companyIds.addAll(new LinkedHashSet<>(ids));
            List<Integer> single = Values.idsOf(user.get("company_id"));
            if (!single.isEmpty()) companyId = single.get(0);
        }
        if (companyIds.isEmpty()) companyIds.add(companyId);
        List<Integer> allowed = CompanyService.allowedCompanyIds(env);
        if (!allowed.isEmpty()) companyId = allowed.get(0);
        return new Context(env.uid, companyId, companyIds, new ArrayList<>(groups), allowed);
    }

    private static Set<String> groupXmlIds(Env root, Set<Integer> groupIds) {
        Set<String> out = new LinkedHashSet<>();
        for (int id : root.store.ids(MetaModelDefs.IR_MODEL_DATA)) {
            Map<String, Object> row = root.store.get(MetaModelDefs.IR_MODEL_DATA, id);
            if (row == null || !ResDefs.RES_GROUPS.equals(row.get("model"))) continue;
            int target = ((Number) row.get("res_id")).intValue();
            if (groupIds.contains(target))
                out.add(row.get("module") + "." + row.get("name"));
        }
        return out;
    }

    private static boolean fieldAllowed(FieldDef f, Set<String> xmlIds, Set<Integer> groupIds,
                                        Collection<Integer> m2mGroups) {
        if ((f == null || f.groups.isEmpty()) && (m2mGroups == null || m2mGroups.isEmpty()))
            return true;
        if (f != null) {
            for (String g : f.groups) {
                if (g.matches("\\d+")) {
                    if (groupIds.contains(Integer.parseInt(g))) return true;
                } else if (xmlIds.contains(g)) {
                    return true;
                }
            }
        }
        if (m2mGroups != null) for (int gid : m2mGroups) if (groupIds.contains(gid)) return true;
        return false;
    }

    /** Group ids declared through the {@code ir.model.fields.groups_id} M2M relation. */
    private static Map<String, List<Integer>> fieldM2mGroups(Env root, String model) {
        Model def = root.reg.model(MetaModelDefs.IR_MODEL_FIELD);
        if (def == null || !def.fields.containsKey("groups_id")) return Map.of();
        int modelId = modelRowId(root, model);
        if (modelId == 0) return Map.of();
        Map<String, List<Integer>> out = new java.util.HashMap<>();
        for (int id : root.store.ids(MetaModelDefs.IR_MODEL_FIELD)) {
            Map<String, Object> row = root.store.get(MetaModelDefs.IR_MODEL_FIELD, id);
            if (row == null) continue;
            Object mid = row.get("model_id");
            if (mid == null || ((Number) mid).intValue() != modelId) continue;
            List<Integer> gids = Values.idsOf(row.get("groups_id"));
            if (!gids.isEmpty()) out.put(String.valueOf(row.get("name")), gids);
        }
        return out;
    }

    private static List<String> groupNamesWithAccess(Env root, int modelId, String mode) {
        List<String> out = new ArrayList<>();
        for (int id : root.store.ids(AclDefs.IR_MODEL_ACCESS)) {
            Map<String, Object> row = root.store.get(AclDefs.IR_MODEL_ACCESS, id);
            if (row == null || !truth(row.get("active"), true)) continue;
            if (!truth(row.get("perm_" + mode), false)) continue;
            Object mid = row.get("model_id");
            if (mid == null || ((Number) mid).intValue() != modelId) continue;
            Object gid = row.get("group_id");
            if (gid == null) continue;
            Map<String, Object> group = root.store.get(ResDefs.RES_GROUPS, ((Number) gid).intValue());
            if (group != null && group.get("name") != null) out.add(String.valueOf(group.get("name")));
        }
        return out;
    }

    @Override
    public void checkModel(Env env, String model, String mode) {
        if (env.uid == Env.SUPERUSER_ID) return;
        Env root = root(env);
        int modelId = modelRowId(root, model);
        Set<Integer> groups = userGroups(root, env.uid);
        List<String> allowed = groupNamesWithAccess(root, modelId, mode);
        for (int id : root.store.ids(AclDefs.IR_MODEL_ACCESS)) {
            Map<String, Object> row = root.store.get(AclDefs.IR_MODEL_ACCESS, id);
            if (row == null || !truth(row.get("active"), true)) continue;
            if (!truth(row.get("perm_" + mode), false)) continue;
            Object mid = row.get("model_id");
            if (mid == null || ((Number) mid).intValue() != modelId) continue;
            Object gid = row.get("group_id");
            if (gid == null || groups.contains(((Number) gid).intValue())) return;
        }
        throw new AccessError(model, mode, env.uid, allowed);
    }

    @Override
    public void checkFields(Env env, String model, Collection<String> fields, String mode) {
        if (env.uid == Env.SUPERUSER_ID) return;
        Model m = env.reg.model(model);
        if (m == null) return;
        Env root = root(env);
        Set<String> xmlIds = groupXmlIds(root, userGroups(root, env.uid));
        Set<Integer> groups = userGroups(root, env.uid);
        Map<String, List<Integer>> m2m = fieldM2mGroups(root, model);
        for (String name : fields) {
            if ("id".equals(name)) continue;
            FieldDef f = m.fields.get(name);
            if (!fieldAllowed(f, xmlIds, groups, m2m.get(name)))
                throw new AccessError(model, mode, env.uid,
                        f == null ? List.of() : f.groups);
        }
    }

    @Override
    public Set<String> visibleFields(Env env, String model) {
        Model m = env.reg.model(model);
        Set<String> out = new LinkedHashSet<>();
        if (m == null) return out;
        if (env.uid == Env.SUPERUSER_ID) {
            out.addAll(m.fields.keySet());
            if (!m.abstractModel) out.add("display_name");
            return out;
        }
        Env root = root(env);
        Set<Integer> groups = userGroups(root, env.uid);
        Set<String> xmlIds = groupXmlIds(root, groups);
        Map<String, List<Integer>> m2m = fieldM2mGroups(root, model);
        for (FieldDef f : m.fields.values())
            if (fieldAllowed(f, xmlIds, groups, m2m.get(f.name))) out.add(f.name);
        if (!m.abstractModel) out.add("display_name");
        return out;
    }

    @Override
    public Set<String> writableFields(Env env, String model) {
        Model m = env.reg.model(model);
        if (m == null) return new LinkedHashSet<>();
        if (env.uid == Env.SUPERUSER_ID) return visibleFields(env, model);
        if (!modelAllowed(env, model, "write")) return new LinkedHashSet<>();
        return visibleFields(env, model);
    }

    /** True when the caller's model ACL allows {@code mode}; never throws. */
    private boolean modelAllowed(Env env, String model, String mode) {
        try {
            checkModel(env, model, mode);
            return true;
        } catch (AccessError e) {
            return false;
        }
    }

    @Override
    public List<Object> ruleDomain(Env env, String model, String mode) {
        if (env.uid == Env.SUPERUSER_ID) return List.of();
        // Odoo skips ir.rule for TransientModel while model/field ACL remain enforced.
        Model def = env.reg.model(model);
        if (def != null && def.transientModel) return List.of();
        Env root = root(env);
        if (root.store.ids(AclDefs.IR_RULE).isEmpty()) return List.of();
        int modelId = modelRowId(root, model);
        if (modelId == 0) return List.of();
        Context ctx = context(root, env);
        Set<Integer> userGroups = new LinkedHashSet<>(ctx.groupIds());
        List<List<Object>> globalDomains = new ArrayList<>();
        List<List<Object>> groupDomains = new ArrayList<>();
        for (int id : root.store.ids(AclDefs.IR_RULE)) {
            Map<String, Object> row = root.store.get(AclDefs.IR_RULE, id);
            if (row == null || !truth(row.get("active"), true)) continue;
            if (!truth(row.get("perm_" + mode), true)) continue;
            Object mid = row.get("model_id");
            if (mid == null || ((Number) mid).intValue() != modelId) continue;
            List<Integer> ruleGroups = Values.idsOf(row.get("groups"));
            boolean matchedGroup = false;
            if (!ruleGroups.isEmpty()) {
                for (int gid : ruleGroups) if (userGroups.contains(gid)) { matchedGroup = true; break; }
                if (!matchedGroup) continue;
            }
            Object parsed = parseDomain(row.get("domain_force") == null ? null
                    : String.valueOf(row.get("domain_force")), ctx);
            @SuppressWarnings("unchecked")
            List<Object> domain = (List<Object>) parsed;
            if (ruleGroups.isEmpty()) globalDomains.add(domain);
            else groupDomains.add(domain);
        }
        if (!groupDomains.isEmpty()) globalDomains.add(combine("|", groupDomains));
        return combine("&", globalDomains);
    }

    @Override
    public void checkRecords(Env env, String model, Collection<Integer> ids, String mode) {
        if (env.uid == Env.SUPERUSER_ID || ids.isEmpty()) return;
        List<Object> domain = ruleDomain(env, model, mode);
        if (domain.isEmpty()) return;
        Env internal = root(env);
        for (int id : ids)
            if (!Domain.match(internal, model, id, domain))
                throw new AccessError(model, mode, env.uid, List.of());
    }

    @Override
    public void checkCreate(Env env, String model, int id) {
        checkRecords(env, model, List.of(id), "create");
    }

    /** Concatenates Odoo prefix domains under a boolean operator (AND / OR). */
    private static List<Object> combine(String op, List<List<Object>> domains) {
        if (domains.isEmpty()) return List.of();
        if (domains.size() == 1) return domains.get(0);
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < domains.size() - 1; i++) out.add(op);
        for (List<Object> d : domains) out.addAll(d);
        return out;
    }
}
