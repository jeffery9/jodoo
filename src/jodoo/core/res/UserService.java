package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/** Odoo res.users login uniqueness, company membership and group access. */
public final class UserService {
    private UserService() {}

    /** Odoo res.users login uniqueness (case-insensitive). */
    public static void checkLogin(Env env, int id) throws Exception {
        Object login = env.read(ResDefs.RES_USERS, id, "login");
        if (login == null || String.valueOf(login).isBlank())
            throw new IllegalArgumentException("missing required field res.users.login");
        String needle = String.valueOf(login).trim().toLowerCase(java.util.Locale.ROOT);
        for (int uid : env.store.ids(ResDefs.RES_USERS)) {
            if (uid == id) continue;
            Object other = env.read(ResDefs.RES_USERS, uid, "login");
            if (other != null && needle.equals(
                    String.valueOf(other).trim().toLowerCase(java.util.Locale.ROOT)))
                throw new IllegalArgumentException("duplicate res.users.login: " + login);
        }
    }

    /** Odoo multi-company consistency: company_id must be one of company_ids. */
    public static void checkCompany(Env env, int id) {
        List<Integer> companies = Values.idsOf(env.read(ResDefs.RES_USERS, id, "company_ids"));
        if (companies.isEmpty()) return;
        List<Integer> current = Values.idsOf(env.read(ResDefs.RES_USERS, id, "company_id"));
        if (!current.isEmpty() && !companies.contains(current.get(0)))
            throw new IllegalArgumentException("company_id is not in company_ids");
    }

    /** Recomputes group closures, user all_group_ids and share flags. */
    public static void sync(Env env) throws Exception {
        GroupService.sync(env);
    }

    /** Odoo user.has_group by external id. */
    public static boolean hasGroup(Env env, int userId, String xmlid) {
        return GroupService.hasGroup(env, userId, xmlid);
    }

    /** Odoo user.has_group by group id. */
    public static boolean hasGroup(Env env, int userId, int groupId) {
        return GroupService.hasGroup(env, userId, groupId);
    }

    /** Defaults company_ids to the user's company when not explicitly provided. */
    public static void prepareCreate(Map<String, Object> vals) {
        if (vals.containsKey("company_id") && !vals.containsKey("company_ids")) {
            vals.put("company_ids", Values.idsOf(vals.get("company_id")));
        }
    }
}
