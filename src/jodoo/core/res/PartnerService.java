package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Odoo res.partner hierarchy, company-type, commercial entity and address semantics. */
public final class PartnerService {
    private PartnerService() {}

    /** Odoo CHECK constraint: a contact must have a name. */
    public static void checkName(Env env, int id) throws Exception {
        Object type = env.read(ResDefs.RES_PARTNER, id, "type");
        Object name = env.read(ResDefs.RES_PARTNER, id, "name");
        if ("contact".equals(String.valueOf(type)) && (name == null || String.valueOf(name).isBlank()))
            throw new IllegalArgumentException("contacts require a name");
    }

    /** Rejects a parent chain that loops back to the record itself. */
    public static void checkParent(Env env, int id) throws Exception {
        Set<Integer> seen = new LinkedHashSet<>();
        int cur = id;
        while (cur > 0) {
            if (!seen.add(cur))
                throw new IllegalArgumentException("cyclic res.partner hierarchy at #" + id);
            Object p = env.read(ResDefs.RES_PARTNER, cur, "parent_id");
            List<Integer> ids = Values.idsOf(p);
            cur = ids.isEmpty() ? 0 : ids.get(0);
        }
    }

    /** Odoo _compute_commercial_partner: top-most company in the parent chain. */
    public static int commercialPartner(Env env, int id) throws Exception {
        Set<Integer> seen = new LinkedHashSet<>();
        int cur = id;
        while (cur > 0) {
            if (!seen.add(cur))
                throw new IllegalArgumentException("cyclic res.partner hierarchy at #" + id);
            if (Values.bool(env.read(ResDefs.RES_PARTNER, cur, "is_company"))) return cur;
            List<Integer> parents = Values.idsOf(env.read(ResDefs.RES_PARTNER, cur, "parent_id"));
            cur = parents.isEmpty() ? 0 : parents.get(0);
        }
        return id;
    }

    /** Odoo _display_address using the country's address_format. */
    public static String displayAddress(Env env, int id) throws Exception {
        Object cid = env.read(ResDefs.RES_PARTNER, id, "country_id");
        List<Integer> countries = Values.idsOf(cid);
        String format = countries.isEmpty()
                ? ResDefs.ADDRESS_FORMAT
                : ResDefs.addressFormat(env, countries.get(0));
        Object sid = env.read(ResDefs.RES_PARTNER, id, "state_id");
        List<Integer> states = Values.idsOf(sid);
        Map<String, String> args = new LinkedHashMap<>();
        args.put("street", str(env.read(ResDefs.RES_PARTNER, id, "street")));
        args.put("street2", str(env.read(ResDefs.RES_PARTNER, id, "street2")));
        args.put("city", str(env.read(ResDefs.RES_PARTNER, id, "city")));
        args.put("zip", str(env.read(ResDefs.RES_PARTNER, id, "zip")));
        args.put("company_name", str(env.read(ResDefs.RES_PARTNER, id, "company_name")));
        args.put("state_code", states.isEmpty() ? ""
                : str(env.read(ResDefs.RES_COUNTRY_STATE, states.get(0), "code")));
        args.put("state_name", states.isEmpty() ? ""
                : str(env.read(ResDefs.RES_COUNTRY_STATE, states.get(0), "name")));
        args.put("country_code", countries.isEmpty() ? ""
                : str(env.read(ResDefs.RES_COUNTRY, countries.get(0), "code")));
        args.put("country_name", countries.isEmpty() ? ""
                : str(env.read(ResDefs.RES_COUNTRY, countries.get(0), "name")));
        return format(format, args);
    }

    /** Odoo format.vat.label.mixin: country-specific VAT label. */
    public static String vatLabel(Env env, int id) {
        List<Integer> countries = Values.idsOf(env.read(ResDefs.RES_PARTNER, id, "country_id"));
        if (countries.isEmpty()) return "VAT";
        Object label = env.read(ResDefs.RES_COUNTRY, countries.get(0), "vat_label");
        return label == null || String.valueOf(label).isBlank() ? "VAT" : String.valueOf(label);
    }

    /** Synchronizes is_company and company_type according to which side the caller wrote. */
    public static void syncCompanyType(Env env, int id, Map<String, Object> vals) throws Exception {
        if (!vals.containsKey("company_type") && !vals.containsKey("is_company")) return;
        boolean company = vals.containsKey("company_type")
                ? "company".equals(String.valueOf(vals.get("company_type")))
                : Values.bool(env.read(ResDefs.RES_PARTNER, id, "is_company"));
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("is_company", company);
        patch.put("company_type", company ? "company" : "person");
        env.write(ResDefs.RES_PARTNER, List.of(id), patch);
    }

    /** Refreshes derived commercial_partner_id and contact_address for partners and descendants. */
    public static void syncDerived(Env env, Collection<Integer> ids) throws Exception {
        Set<Integer> targets = new LinkedHashSet<>(ids);
        for (int id : ids) targets.addAll(descendants(env, id));
        for (int id : targets) {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("commercial_partner_id", commercialPartner(env, id));
            patch.put("contact_address", displayAddress(env, id));
            env.write(ResDefs.RES_PARTNER, List.of(id), patch);
        }
    }

    private static Set<Integer> descendants(Env env, int root) {
        Set<Integer> out = new LinkedHashSet<>();
        Set<Integer> visited = new LinkedHashSet<>();
        List<Integer> frontier = new ArrayList<>();
        frontier.add(root);
        while (!frontier.isEmpty()) {
            int cur = frontier.remove(0);
            for (int cid : env.store.ids(ResDefs.RES_PARTNER)) {
                if (!visited.add(cid)) continue;
                List<Integer> parents = Values.idsOf(
                        env.read(ResDefs.RES_PARTNER, cid, "parent_id"));
                if (parents.contains(cur)) {
                    out.add(cid);
                    frontier.add(cid);
                }
            }
        }
        out.remove(root);
        return out;
    }

    private static String format(String pattern, Map<String, String> args) {
        String out = pattern;
        for (Map.Entry<String, String> e : args.entrySet())
            out = out.replace("%(" + e.getKey() + ")s", e.getValue());
        List<String> lines = new ArrayList<>();
        for (String line : out.split("\n", -1)) {
            String clean = line.trim();
            if (!clean.isEmpty()) lines.add(clean);
        }
        return String.join("\n", lines);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
