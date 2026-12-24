package jodoo.core.res;

import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;
import jodoo.core.expr.Values;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validation hooks, derived-field synchronization and HTTP adapter for base res.* models. */
public final class ResAdmin {
    public record RpcOutcome(Object result, boolean handled) {}
    public static final RpcOutcome PASSTHROUGH = new RpcOutcome(null, false);

    private final RegistryManager mgr;
    private final Store store;

    public ResAdmin(RegistryManager mgr, Store store) {
        for (String name : ResDefs.names())
            if (mgr.current().model(name) == null)
                throw new IllegalArgumentException("res model not registered: " + name);
        this.mgr = mgr;
        this.store = store;
    }

    /** Validates res.* semantics before delegating create to Env. */
    public static int validateAndCreate(Env env, String model, Map<String, Object> vals)
            throws Exception {
        Map<String, Object> copy = new LinkedHashMap<>(vals);
        switch (model) {
            case ResDefs.RES_PARTNER -> {
                int id = env.create(model, copy);
                PartnerService.syncCompanyType(env, id, copy);
                PartnerService.syncDerived(env, List.of(id));
                CompanyService.syncFromPartner(env, List.of(id), copy);
                return id;
            }
            case ResDefs.RES_COMPANY -> {
                if (!copy.containsKey("partner_id")) {
                    Map<String, Object> pvals = new LinkedHashMap<>();
                    for (String f : List.of("name", "street", "street2", "zip", "city",
                            "state_id", "country_id", "email", "phone", "website", "vat",
                            "company_registry"))
                        if (copy.containsKey(f)) pvals.put(f, copy.get(f));
                    copy.put("partner_id", env.create(ResDefs.RES_PARTNER, pvals));
                }
                int id = env.create(model, copy);
                CompanyService.sync(env, id, copy);
                return id;
            }
            case ResDefs.RES_USERS -> {
                UserService.prepareCreate(copy);
                int id = env.create(model, copy);
                GroupService.sync(env);
                return id;
            }
            case ResDefs.RES_GROUPS -> {
                int id = env.create(model, copy);
                GroupService.sync(env);
                return id;
            }
            case ResDefs.RES_PARTNER_BANK -> {
                int id = env.create(model, copy);
                syncBankNumber(env, id, copy);
                return id;
            }
            default -> { return env.create(model, copy); }
        }
    }

    /** Validates res.* semantics before delegating write to Env. */
    public static void validateAndWrite(Env env, String model, Collection<Integer> ids,
                                        Map<String, Object> vals) throws Exception {
        Map<String, Object> copy = new LinkedHashMap<>(vals);
        List<Integer> targets = List.copyOf(ids);
        switch (model) {
            case ResDefs.RES_PARTNER -> {
                env.write(model, targets, copy);
                for (int id : targets) PartnerService.syncCompanyType(env, id, copy);
                PartnerService.syncDerived(env, targets);
                CompanyService.syncFromPartner(env, targets, copy);
            }
            case ResDefs.RES_COMPANY -> {
                env.write(model, targets, copy);
                for (int id : targets) CompanyService.sync(env, id, copy);
            }
            case ResDefs.RES_USERS, ResDefs.RES_GROUPS -> {
                env.write(model, targets, copy);
                GroupService.sync(env);
            }
            case ResDefs.RES_PARTNER_BANK -> {
                env.write(model, targets, copy);
                for (int id : targets) syncBankNumber(env, id, copy);
            }
            default -> env.write(model, targets, copy);
        }
    }

    private static void syncBankNumber(Env env, int id, Map<String, Object> vals) throws Exception {
        if (!vals.containsKey("acc_number")) return;
        String raw = String.valueOf(vals.get("acc_number"));
        String sanitized = raw.replaceAll("[\\s.\\-]", "").toUpperCase(java.util.Locale.ROOT);
        env.write(ResDefs.RES_PARTNER_BANK, List.of(id), Map.of("sanitized_acc_number", sanitized));
    }

    /** Routes res.* semantic methods; returns PASSTHROUGH for unrelated calls. */
    public RpcOutcome handleRpc(Env env, String model, String method, List<?> args)
            throws Exception {
        if (!ResDefs.isResModel(model)) return PASSTHROUGH;
        Object result = switch (method) {
            case "create" -> validateAndCreate(env, model, asMap(args.get(0)));
            case "write" -> {
                validateAndWrite(env, model, ints(args.get(0)), asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                env.unlink(model, ints(args.get(0)));
                yield true;
            }
            case "get_commercial_partner" -> PartnerService.commercialPartner(env, firstId(args));
            case "display_address" -> PartnerService.displayAddress(env, firstId(args));
            case "get_vat_label" -> PartnerService.vatLabel(env, firstId(args));
            case "get_root" -> CompanyService.root(env, firstId(args));
            case "implied_groups" -> GroupService.allImplied(env, firstId(args));
            case "implying_groups" -> GroupService.allImpliedBy(env, firstId(args));
            case "has_group" -> {
                int uid = ints(args.get(0)).get(0);
                yield args.size() > 1 ? UserGroupCall.hasGroup(env, uid, args.get(1)) : false;
            }
            case "sync_groups" -> {
                GroupService.sync(env);
                yield true;
            }
            default -> null;
        };
        return result == null ? PASSTHROUGH : new RpcOutcome(result, true);
    }

    /** Handles /admin res actions; returns null for unknown actions. */
    public Map<String, Object> handle(String action, Map<String, Object> req) throws Exception {
        Env env = new Env(mgr.current(), store);
        return switch (action) {
            case "get_res_models" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("generation", mgr.generation());
                out.put("res_models", ResDefs.summary());
                yield out;
            }
            case "sync_groups" -> {
                GroupService.sync(env);
                yield Map.of("generation", mgr.generation(), "synced", true);
            }
            case "has_group" -> Map.of("result", UserGroupCall.hasGroup(env,
                    intOrNull(req.get("user_id")), str(req.get("xmlid"))));
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static int firstId(Object o) {
        return ints(o).get(0);
    }

    private static int intOrNull(Object o) {
        return o instanceof Number n ? n.intValue()
                : o == null ? 0 : Integer.parseInt(String.valueOf(o));
    }

    private static List<Integer> ints(Object o) {
        if (o instanceof Number n) return List.of(n.intValue());
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }

    private static final class UserGroupCall {
        static boolean hasGroup(Env env, int uid, Object arg) {
            if (arg instanceof Number n) return UserService.hasGroup(env, uid, n.intValue());
            return UserService.hasGroup(env, uid, String.valueOf(arg));
        }
    }
}
