package jodoo.core.res;

import jodoo.core.ir.AclDefs;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Materializes the Odoo-style non-interactive {@code base.public_user} and its
 * minimal read-only ACL through {@code base.group_public}. The public user is
 * pinned to the reserved {@link Env#PUBLIC_UID} so it can never be confused with
 * the superuser sentinel or an interactive account.
 */
public final class PublicUserService {
    public static final String XMLID = "base.public_user";
    public static final String GROUP_XMLID = "base.group_public";
    public static final String PARTNER_XMLID = "base.public_partner";
    public static final String LOGIN = "public";

    /** Models the public principal may read; no write, create or unlink grants exist. */
    public static final List<String> PUBLIC_READ_MODELS = List.of(
            "res.partner", "res.company", "res.currency", "res.lang",
            "ir.ui.menu", "ir.ui.view", "ir.actions.act_window");

    private PublicUserService() {}

    /** Returns the materialized public uid, or {@link Env#PUBLIC_UID} when data is absent. */
    public static int publicUid(Env root) {
        if (root.reg.model(ResDefs.RES_USERS) == null || root.reg.model(XmlIds.MODEL) == null)
            return Env.PUBLIC_UID;
        try {
            XmlIds.Ref ref = XmlIds.find(root, XMLID);
            if (ref != null && ref.resId() > 0
                    && root.store.get(ResDefs.RES_USERS, ref.resId()) != null)
                return ref.resId();
        } catch (RuntimeException ignored) { /* no materialized public user yet */ }
        return Env.PUBLIC_UID;
    }

    /** Idempotently ensures the public group, user and minimal read-only ACL exist. */
    public static int ensure(Env root) throws Exception {
        if (root.reg.model(ResDefs.RES_USERS) == null
                || root.reg.model(ResDefs.RES_GROUPS) == null
                || root.reg.model(ResDefs.RES_PARTNER) == null
                || root.reg.model(AclDefs.IR_MODEL_ACCESS) == null
                || root.reg.model(XmlIds.MODEL) == null)
            return Env.PUBLIC_UID;
        XmlIds.Ref existing = XmlIds.find(root, XMLID);
        if (existing != null && root.store.get(ResDefs.RES_USERS, Env.PUBLIC_UID) != null
                && XmlIds.find(root, "base.acl_public_res_partner") != null)
            return existing.resId();
        int groupId = ensureGroup(root);
        int partnerId = ensurePartner(root);
        int uid = ensureUser(root, groupId, partnerId);
        ensureAcl(root, groupId);
        return uid;
    }

    private static int ensureGroup(Env root) throws Exception {
        XmlIds.Ref ref = XmlIds.find(root, GROUP_XMLID);
        if (ref != null && root.store.get(ResDefs.RES_GROUPS, ref.resId()) != null)
            return ref.resId();
        int id = root.create(ResDefs.RES_GROUPS, Map.of("name", "Public", "share", true));
        XmlIds.register(root, GROUP_XMLID, ResDefs.RES_GROUPS, id, true);
        return id;
    }

    private static int ensurePartner(Env root) throws Exception {
        XmlIds.Ref ref = XmlIds.find(root, PARTNER_XMLID);
        if (ref != null && root.store.get(ResDefs.RES_PARTNER, ref.resId()) != null)
            return ref.resId();
        int id = root.create(ResDefs.RES_PARTNER, Map.of("name", "Public User", "active", true));
        XmlIds.register(root, PARTNER_XMLID, ResDefs.RES_PARTNER, id, true);
        return id;
    }

    private static int ensureUser(Env root, int groupId, int partnerId) throws Exception {
        XmlIds.Ref ref = XmlIds.find(root, XMLID);
        if (ref != null && root.store.get(ResDefs.RES_USERS, ref.resId()) != null)
            return ref.resId();
        if (root.store.get(ResDefs.RES_USERS, Env.PUBLIC_UID) != null)
            return Env.PUBLIC_UID;
        List<Integer> companies = root.store.ids(ResDefs.RES_COMPANY);
        int companyId = companies.isEmpty() ? 0 : companies.get(0);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", Env.PUBLIC_UID);
        row.put("name", "Public User");
        row.put("partner_id", partnerId);
        row.put("login", LOGIN);
        row.put("password", null);
        row.put("active", true);
        row.put("company_id", companyId);
        row.put("company_ids", companyId > 0 ? List.of(companyId) : List.of());
        row.put("group_ids", List.of(groupId));
        row.put("all_group_ids", List.of(groupId));
        row.put("share", true);
        row.put("role", "group_user");
        row.put("create_uid", Env.SUPERUSER_ID);
        row.put("write_uid", Env.SUPERUSER_ID);
        root.store.put(ResDefs.RES_USERS, Env.PUBLIC_UID, row);
        XmlIds.register(root, XMLID, ResDefs.RES_USERS, Env.PUBLIC_UID, true);
        return Env.PUBLIC_UID;
    }

    private static void ensureAcl(Env root, int groupId) throws Exception {
        if (root.reg.model(MetaModelDefs.IR_MODEL) == null) return;
        for (String model : PUBLIC_READ_MODELS) {
            String xmlid = "base.acl_public_" + model.replace('.', '_');
            if (XmlIds.find(root, xmlid) != null) continue;
            int modelId = modelRowId(root, model);
            if (modelId <= 0) continue;
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("name", "public." + model + ".read");
            vals.put("model_id", modelId);
            vals.put("group_id", groupId);
            vals.put("active", true);
            vals.put("perm_read", true);
            vals.put("perm_write", false);
            vals.put("perm_create", false);
            vals.put("perm_unlink", false);
            int id = root.create(AclDefs.IR_MODEL_ACCESS, vals);
            XmlIds.register(root, xmlid, AclDefs.IR_MODEL_ACCESS, id, true);
        }
    }

    private static int modelRowId(Env root, String model) {
        for (int id : root.store.ids(MetaModelDefs.IR_MODEL)) {
            Map<String, Object> row = root.store.get(MetaModelDefs.IR_MODEL, id);
            if (row != null && model.equals(row.get("model"))) return id;
        }
        return 0;
    }
}
