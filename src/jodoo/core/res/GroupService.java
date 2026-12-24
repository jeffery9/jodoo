package jodoo.core.res;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Odoo res.groups implied hierarchy, transitive closure and user group membership. */
public final class GroupService {
    private GroupService() {}

    /** Rejects an implied_ids cycle reachable from any of the given groups. */
    public static void checkImplied(Env env, Collection<Integer> ids) throws Exception {
        for (int id : ids) {
            if (reachable(env, id, id, new LinkedHashSet<>()))
                throw new IllegalArgumentException("cyclic res.groups implied hierarchy at #" + id);
        }
    }

    /** Transitive implied groups including the group itself (Odoo all_implied_ids). */
    public static List<Integer> allImplied(Env env, int id) {
        Set<Integer> out = new LinkedHashSet<>();
        out.add(id);
        collect(env, id, "implied_ids", new LinkedHashSet<>(), out);
        return new ArrayList<>(out);
    }

    /** Transitive implying groups including the group itself (Odoo all_implied_by_ids). */
    public static List<Integer> allImpliedBy(Env env, int id) {
        Set<Integer> sorted = new TreeSet<>();
        sorted.add(id);
        for (int gid : env.store.ids(ResDefs.RES_GROUPS))
            if (allImplied(env, gid).contains(id)) sorted.add(gid);
        return new ArrayList<>(sorted);
    }

    /** Directly implying groups (Odoo implied_by_ids). */
    public static List<Integer> impliedBy(Env env, int id) {
        Set<Integer> sorted = new TreeSet<>();
        for (int gid : env.store.ids(ResDefs.RES_GROUPS))
            if (Values.idsOf(env.read(ResDefs.RES_GROUPS, gid, "implied_ids")).contains(id))
                sorted.add(gid);
        return new ArrayList<>(sorted);
    }

    /** Recomputes derived group closures, user all_group_ids and share flags. */
    public static void sync(Env env) throws Exception {
        Map<Integer, List<Integer>> implied = new java.util.LinkedHashMap<>();
        for (int gid : env.store.ids(ResDefs.RES_GROUPS)) {
            implied.put(gid, allImplied(env, gid));
            env.write(ResDefs.RES_GROUPS, List.of(gid), Map.of(
                    "implied_by_ids", impliedBy(env, gid),
                    "all_implied_ids", implied.get(gid),
                    "all_implied_by_ids", allImpliedBy(env, gid)));
        }
        int internalGroup = 0;
        try { internalGroup = env.refId("base.group_user"); }
        catch (IllegalArgumentException ignored) { /* no internal group configured */ }
        for (int uid : env.store.ids(ResDefs.RES_USERS)) {
            Set<Integer> all = new LinkedHashSet<>();
            for (int gid : Values.idsOf(env.read(ResDefs.RES_USERS, uid, "group_ids")))
                all.addAll(implied.getOrDefault(gid, allImplied(env, gid)));
            // env.write triggers group constraints only on implied_ids, so closures are safe.
            env.write(ResDefs.RES_USERS, List.of(uid), Map.of(
                    "all_group_ids", new ArrayList<>(all),
                    "share", internalGroup == 0 || !all.contains(internalGroup)));
        }
    }

    /** Odoo user.has_group(xmlid): checks explicit and implied group memberships. */
    public static boolean hasGroup(Env env, int userId, String xmlid) {
        if (xmlid == null || xmlid.isBlank()) return false;
        try {
            int gid = env.refId(xmlid);
            return ResDefs.RES_GROUPS.equals(env.ref(xmlid).model()) && hasGroup(env, userId, gid);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** Odoo user.has_group(group_id): checks explicit and implied group memberships. */
    public static boolean hasGroup(Env env, int userId, int groupId) {
        for (int gid : Values.idsOf(env.read(ResDefs.RES_USERS, userId, "group_ids")))
            if (allImplied(env, gid).contains(groupId)) return true;
        return false;
    }

    private static boolean reachable(Env env, int from, int target, Set<Integer> seen)
            throws Exception {
        if (!seen.add(from)) return false;
        for (int next : Values.idsOf(env.read(ResDefs.RES_GROUPS, from, "implied_ids"))) {
            if (next == target || reachable(env, next, target, seen)) return true;
        }
        return false;
    }

    private static void collect(Env env, int from, String field, Set<Integer> active,
                                Set<Integer> out) {
        if (!active.add(from)) return;
        for (int next : Values.idsOf(env.read(ResDefs.RES_GROUPS, from, field))) {
            if (out.add(next)) collect(env, next, field, active, out);
        }
    }
}
