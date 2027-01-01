package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Audit trail helpers for accounting events (§12.3). */
public final class AccountAuditLogService {
    private AccountAuditLogService() {}

    public static int log(Env env, String action, String model, int resId, Integer company)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", action);
        vals.put("model", model);
        vals.put("res_id", resId);
        vals.put("actor_id", env.uid);
        vals.put("company_id", company);
        vals.put("created_at", java.time.Instant.now().toString());
        vals.put("detail", "");
        return env.create("account.audit.log", vals);
    }
}
