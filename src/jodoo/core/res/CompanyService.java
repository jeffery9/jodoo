package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Odoo res.company hierarchy and partner address mirroring. */
public final class CompanyService {
    private static final List<String> MIRRORED = List.of(
            "name", "street", "street2", "zip", "city", "state_id", "country_id",
            "email", "phone", "website", "vat", "company_registry");

    private CompanyService() {}

    /** Rejects a company parent chain that loops back to itself. */
    public static void checkParent(Env env, int id) throws Exception {
        Set<Integer> seen = new LinkedHashSet<>();
        int cur = id;
        while (cur > 0) {
            if (!seen.add(cur))
                throw new IllegalArgumentException("cyclic res.company hierarchy at #" + id);
            List<Integer> parents = Values.idsOf(env.read(ResDefs.RES_COMPANY, cur, "parent_id"));
            cur = parents.isEmpty() ? 0 : parents.get(0);
        }
    }

    /** Odoo root_id: top-most company in the parent chain. */
    public static int root(Env env, int id) throws Exception {
        Set<Integer> seen = new LinkedHashSet<>();
        int cur = id;
        while (true) {
            if (!seen.add(cur))
                throw new IllegalArgumentException("cyclic res.company hierarchy at #" + id);
            List<Integer> parents = Values.idsOf(env.read(ResDefs.RES_COMPANY, cur, "parent_id"));
            if (parents.isEmpty()) return cur;
            cur = parents.get(0);
        }
    }

    /** Odoo parent_path: materialized path of ids ending with '/'. */
    public static String parentPath(Env env, int id) {
        List<Integer> parent = Values.idsOf(env.read(ResDefs.RES_COMPANY, id, "parent_id"));
        if (parent.isEmpty()) return id + "/";
        String base = String.valueOf(env.read(ResDefs.RES_COMPANY, parent.get(0), "parent_path"));
        if (base == null || base.isBlank()) base = parent.get(0) + "/";
        return base + id + "/";
    }

    /**
     * Synchronizes the company's partner and mirrored address fields.
     * Company writes propagate to the partner; partner writes are reflected back
     * into the company on subsequent create/write through ResAdmin.
     */
    public static void sync(Env env, int id, Map<String, Object> vals) throws Exception {
        Object partnerRef = vals.containsKey("partner_id")
                ? vals.get("partner_id")
                : env.read(ResDefs.RES_COMPANY, id, "partner_id");
        List<Integer> pids = Values.idsOf(partnerRef);
        int pid;
        if (pids.isEmpty()) {
            Map<String, Object> pvals = new LinkedHashMap<>();
            for (String f : MIRRORED) if (vals.containsKey(f)) pvals.put(f, vals.get(f));
            pid = env.create(ResDefs.RES_PARTNER, pvals);
            env.write(ResDefs.RES_COMPANY, List.of(id), Map.of("partner_id", pid));
        } else {
            pid = pids.get(0);
            Map<String, Object> pvals = new LinkedHashMap<>();
            for (String f : MIRRORED) if (vals.containsKey(f)) pvals.put(f, vals.get(f));
            if (!pvals.isEmpty()) env.write(ResDefs.RES_PARTNER, List.of(pid), pvals);
            else {
                // Mirror partner -> company when only unrelated company fields were written.
                Map<String, Object> cvals = new LinkedHashMap<>();
                for (String f : MIRRORED) cvals.put(f, env.read(ResDefs.RES_PARTNER, pid, f));
                env.write(ResDefs.RES_COMPANY, List.of(id), cvals);
            }
        }
        Map<String, Object> patch = new LinkedHashMap<>();
        patch.put("parent_path", parentPath(env, id));
        patch.put("root_id", root(env, id));
        patch.put("bank_ids", ResDefs.bankIds(env, pid));
        env.write(ResDefs.RES_COMPANY, List.of(id), patch);
    }

    /** Reflects a partner address update into every company pointing to that partner. */
    public static void syncFromPartner(Env env, Collection<Integer> partnerIds,
                                       Map<String, Object> vals) throws Exception {
        for (int companyId : env.store.ids(ResDefs.RES_COMPANY)) {
            List<Integer> pids = Values.idsOf(
                    env.read(ResDefs.RES_COMPANY, companyId, "partner_id"));
            if (pids.isEmpty() || !partnerIds.contains(pids.get(0))) continue;
            Map<String, Object> patch = new LinkedHashMap<>();
            boolean any = false;
            for (String f : MIRRORED) {
                if (vals.containsKey(f)) {
                    patch.put(f, vals.get(f));
                    any = true;
                }
            }
            if (any) patch.put("bank_ids", ResDefs.bankIds(env, pids.get(0)));
            if (!patch.isEmpty()) env.write(ResDefs.RES_COMPANY, List.of(companyId), patch);
        }
    }
}
