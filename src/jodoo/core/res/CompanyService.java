package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.orm.Env;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Odoo res.company hierarchy, partner address mirroring and multi-company context rules. */
public final class CompanyService {
    private static final List<String> MIRRORED = List.of(
            "name", "street", "street2", "zip", "city", "state_id", "country_id",
            "email", "phone", "website", "vat", "company_registry");

    private CompanyService() {}

    /**
     * Validates and returns the caller's {@code allowed_company_ids} (Odoo multi-company).
     * When absent, defaults to the user's {@code company_ids}; when present, it must be a
     * non-empty subset of the user's allowed companies. Metadata reads use a root Env so
     * this never recurses into ACL evaluation.
     */
    public static List<Integer> allowedCompanyIds(Env env) {
        Env root = new Env(env.reg, env.store);
        Map<String, Object> user = root.store.get(ResDefs.RES_USERS, env.uid);
        List<Integer> memberOf = user == null ? List.of() : Values.idsOf(user.get("company_ids"));
        if (memberOf.isEmpty() && user != null)
            memberOf = Values.idsOf(user.get("company_id"));
        Object raw = env.context().get("allowed_company_ids");
        if (raw == null) {
            if (env.uid == Env.SUPERUSER_ID && memberOf.isEmpty()) return List.of();
            return memberOf.isEmpty() ? List.of(1) : List.copyOf(new LinkedHashSet<>(memberOf));
        }
        if (raw instanceof Collection<?> c) {
            for (Object o : c)
                if (!(o instanceof Number))
                    throw new IllegalArgumentException("allowed_company_ids must contain company ids");
        }
        List<Integer> requested = Values.idsOf(raw);
        if (requested.isEmpty())
            throw new IllegalArgumentException("allowed_company_ids must be a non-empty list of company ids");
        if (requested.size() != new LinkedHashSet<>(requested).size())
            throw new IllegalArgumentException("duplicate company id in allowed_company_ids");
        if (user == null) {
            if (env.uid != Env.SUPERUSER_ID)
                throw new IllegalArgumentException("unknown res.users id: " + env.uid);
        } else if (!memberOf.containsAll(requested)) {
            throw new IllegalArgumentException("allowed_company_ids must be a subset of company_ids");
        }
        return List.copyOf(requested);
    }

    /** Odoo {@code env.company.id}: the first allowed company. */
    public static int currentCompany(Env env) {
        List<Integer> allowed = allowedCompanyIds(env);
        return allowed.isEmpty() ? 1 : allowed.get(0);
    }

    /**
     * Odoo {@code check_company} consistency for company-bound models: an explicit
     * {@code company_id} must belong to {@code allowed_company_ids}, an existing record's
     * company cannot be changed, and referenced records on {@code company_id}-bearing
     * comodels must belong to the same company. Called only for ACL-enforced environments;
     * {@code context.check_company = false} disables the check explicitly.
     */
    public static void checkCompany(Env env, String model, Map<String, Object> vals,
                                    Integer recordId) throws Exception {
        if (env.uid == Env.SUPERUSER_ID || Boolean.FALSE.equals(env.context().get("check_company")))
            return;
        Model def = env.reg.model(model);
        if (def == null || !def.fields.containsKey("company_id")) return;
        Env root = new Env(env.reg, env.store);
        List<Integer> allowed = allowedCompanyIds(env);
        Object requested = vals.get("company_id");
        List<Integer> requestedIds = Values.idsOf(requested);
        if (!allowed.containsAll(requestedIds))
            throw new IllegalArgumentException("company_id outside allowed_company_ids: " + requestedIds);
        Map<String, Object> existing = recordId == null ? null : root.store.get(model, recordId);
        if (existing != null && vals.containsKey("company_id")
                && !java.util.Objects.equals(existing.get("company_id"), requested))
            throw new IllegalArgumentException("cannot change company_id on existing " + model);
        Object effective = recordId == null ? requested
                : (vals.containsKey("company_id") ? requested : existing == null ? null : existing.get("company_id"));
        List<Integer> effectiveIds = Values.idsOf(effective);
        if (effectiveIds.isEmpty()) return;
        int company = effectiveIds.get(0);
        for (Map.Entry<String, Object> e : vals.entrySet()) {
            if ("company_id".equals(e.getKey())) continue;
            FieldDef f = def.fields.get(e.getKey());
            if (f == null || f.type != FieldType.MANY2ONE || f.comodel == null) continue;
            Model comodel = env.reg.model(f.comodel);
            if (comodel == null || !comodel.fields.containsKey("company_id")) continue;
            for (int refId : Values.idsOf(e.getValue())) {
                Map<String, Object> ref = root.store.get(f.comodel, refId);
                if (ref == null) continue;
                List<Integer> refCompanies = Values.idsOf(ref.get("company_id"));
                if (!refCompanies.isEmpty() && !refCompanies.contains(company))
                    throw new IllegalArgumentException("cross-company reference " + model + "."
                            + e.getKey() + " -> " + f.comodel + "#" + refId);
            }
        }
    }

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
