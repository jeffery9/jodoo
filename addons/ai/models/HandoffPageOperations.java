package jodoo.addons.ai.models;

import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ServerActionService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.orm.Env;
import jodoo.core.orm.OnchangeService;
import jodoo.core.orm.Query;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Operator-scoped Page Operations per {@code docs/AGENT-HANDOFF-PAGE-SPEC.md}
 * (JAH-EXEC-001, JAH-EXEC-002): every operation runs in an {@code Env} whose
 * uid is the bound Operator Principal, without {@code sudo()}, narrowed by the
 * page grant as a default-deny subset of the operator ACL. Domain restrictions
 * intersect record rules, field restrictions filter reads and writes, related
 * models need their own grant entry, control surfaces and self-mutation are
 * rejected, and every success or denial is audited.
 */
public final class HandoffPageOperations {
    private static final Pattern MODEL_NAME = Pattern.compile(
            "^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final Pattern METHOD_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");
    private static final Set<String> FORBIDDEN_METHODS = Set.of(
            "create", "write", "unlink", "read", "search", "search_count", "search_read",
            "read_group", "name_get", "name_search", "name_create", "fields_get",
            "default_get", "onchange", "copy", "sudo", "withUser", "withContext",
            "withCompany", "withEnv", "withAcl", "exists", "ensureOne");
    private static final Set<String> FORBIDDEN_KWARGS = Set.of(
            "sudo", "uid", "withUser", "withContext", "withCompany", "withEnv", "withAcl");
    private static final Set<String> CONTROL_WRITE_MODELS = Set.of(
            "res.users", "res.groups", "res.company");
    private static final Set<String> AGGREGATE_OPS = Set.of(
            "sum", "avg", "min", "max", "count");
    private static final String ATTACHMENT_MODEL = IrDefs.IR_ATTACHMENT;
    private static final String SERVER_ACTION_MODEL = IrDefs.IR_ACTIONS_SERVER;

    private record Context(Env env, int pageId, Map<String, Object> page,
                           HandoffGrant grant, int operatorUid, int version) {}

    @FunctionalInterface
    private interface Work<T> {
        T run(Context ctx) throws Exception;
    }

    private HandoffPageOperations() {}

    /**
     * Returns the operator-scoped environment for a published page and its
     * bound operator. The caller must be the bound operator and must not be
     * the superuser; binding validity is re-checked on every access.
     */
    public static Env operatorEnv(Env caller, int pageId, Instant now) throws Exception {
        Context ctx = open(caller, pageId, "open", now);
        return ctx.env;
    }

    /** Returns page metadata, grant and result contract to the bound operator. */
    public static Map<String, Object> describe(Env caller, int pageId, Instant now)
            throws Exception {
        return run(caller, pageId, "describe", null, null, now, ctx -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("page_id", ctx.pageId);
            out.put("name", ctx.page.get("name"));
            out.put("state", ctx.page.get("state"));
            out.put("version", ctx.version);
            out.put("content_hash", ctx.page.get("content_hash"));
            out.put("checkpoint_kind", ctx.page.get("checkpoint_kind"));
            out.put("target_model", ctx.page.get("target_model"));
            out.put("target_res_id", HandoffPageService.intOf(ctx.page.get("target_res_id")));
            out.put("grant", jodoo.core.store.Json.parse(
                    HandoffPageService.str(ctx.page.get("grant_json"))));
            out.put("result_contract", jodoo.core.store.Json.parse(
                    HandoffPageService.str(ctx.page.get("result_contract_json"))));
            return out;
        });
    }

    public static List<Integer> search(Env caller, int pageId, String model, List<Object> domain,
                                       String order, Integer limit, Integer offset,
                                       Instant now) throws Exception {
        return run(caller, pageId, "search", model, "search", now, ctx -> {
            requireGrant(ctx, model, "search");
            List<Object> effective = grantDomain(ctx, model, "search", domain);
            String checkedOrder = checkOrder(ctx, model, "search", order);
            Query query = new Query(effective, checkedOrder,
                    offset == null ? 0 : offset, limit, null);
            return ctx.env.search(model, query);
        });
    }

    public static int searchCount(Env caller, int pageId, String model, List<Object> domain,
                                  Instant now) throws Exception {
        return run(caller, pageId, "search_count", model, "search_count", now, ctx -> {
            requireGrant(ctx, model, "search_count");
            List<Object> effective = grantDomain(ctx, model, "search_count", domain);
            return ctx.env.searchCount(model, Query.of().domain(effective));
        });
    }

    public static List<Map<String, Object>> searchRead(Env caller, int pageId, String model,
                                                       List<Object> domain, List<String> fields,
                                                       String order, Integer limit, Integer offset,
                                                       Instant now) throws Exception {
        return run(caller, pageId, "search_read", model, "search_read", now, ctx -> {
            requireGrant(ctx, model, "search_read");
            List<String> filtered = readFields(ctx, model, "search_read", fields);
            List<Object> effective = grantDomain(ctx, model, "search_read", domain);
            String checkedOrder = checkOrder(ctx, model, "search_read", order);
            Query query = new Query(effective, checkedOrder,
                    offset == null ? 0 : offset, limit, null);
            List<Integer> ids = ctx.env.search(model, query);
            return ctx.env.read(model, ids, filtered);
        });
    }

    public static List<Map<String, Object>> read(Env caller, int pageId, String model,
                                                 List<Integer> ids, List<String> fields,
                                                 Instant now) throws Exception {
        return run(caller, pageId, "read", model, "read", now, ctx -> {
            requireGrant(ctx, model, "read");
            List<Integer> requested = ids == null ? List.of() : ids;
            if (requested.isEmpty()) return List.of();
            checkIdsAllowed(ctx, model, "read", requested);
            List<String> filtered = readFields(ctx, model, "read", fields);
            return ctx.env.read(model, requested, filtered);
        });
    }

    public static int create(Env caller, int pageId, String model, Map<String, Object> vals,
                             Instant now) throws Exception {
        return run(caller, pageId, "create", model, "create", now, ctx -> {
            requireGrant(ctx, model, "create");
            checkWriteFields(ctx, model, "create", vals);
            Map<String, Object> input = vals == null ? Map.of() : vals;
            int id = ATTACHMENT_MODEL.equals(model)
                    ? AttachmentService.validateAndCreate(ctx.env, input)
                    : ctx.env.create(model, input);
            checkIdAllowed(ctx, model, "create", id);
            return id;
        });
    }

    public static boolean write(Env caller, int pageId, String model, List<Integer> ids,
                                Map<String, Object> vals, Instant now) throws Exception {
        return run(caller, pageId, "write", model, "write", now, ctx -> {
            requireGrant(ctx, model, "write");
            List<Integer> requested = ids == null ? List.of() : ids;
            if (requested.isEmpty()) return false;
            checkIdsAllowed(ctx, model, "write", requested);
            checkWriteFields(ctx, model, "write", vals);
            Map<String, Object> input = vals == null ? Map.of() : vals;
            if (ATTACHMENT_MODEL.equals(model))
                AttachmentService.validateAndWrite(ctx.env, requested, input);
            else ctx.env.write(model, requested, input);
            return true;
        });
    }

    public static boolean unlink(Env caller, int pageId, String model, List<Integer> ids,
                                 Instant now) throws Exception {
        return run(caller, pageId, "unlink", model, "unlink", now, ctx -> {
            requireGrant(ctx, model, "unlink");
            List<Integer> requested = ids == null ? List.of() : ids;
            if (requested.isEmpty()) return false;
            checkIdsAllowed(ctx, model, "unlink", requested);
            ctx.env.unlink(model, requested);
            return true;
        });
    }

    public static Map<String, Object> fieldsGet(Env caller, int pageId, String model,
                                                List<String> requested, List<String> attributes,
                                                Instant now) throws Exception {
        return run(caller, pageId, "fields_get", model, "fields_get", now, ctx -> {
            requireGrant(ctx, model, "fields_get");
            Set<String> allowed = allowedReadFields(ctx, model, "fields_get");
            Map<String, Object> all = ctx.env.fieldsGet(model, List.of(), attributes);
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : all.entrySet()) {
                if (!allowed.contains(entry.getKey())) continue;
                if (requested != null && !requested.isEmpty()
                        && !requested.contains(entry.getKey())) continue;
                out.put(entry.getKey(), entry.getValue());
            }
            return out;
        });
    }

    public static List<Map<String, Object>> readGroup(Env caller, int pageId, String model,
                                                      List<Object> domain, List<String> groupBy,
                                                      List<String> aggregates, String order,
                                                      Integer limit, Integer offset, Instant now)
            throws Exception {
        return run(caller, pageId, "read_group", model, "read_group", now, ctx -> {
            requireGrant(ctx, model, "read_group");
            Set<String> allowed = allowedReadFields(ctx, model, "read_group");
            List<String> groups = groupBy == null ? List.of() : groupBy;
            for (String spec : groups) {
                String field = groupBaseField(spec);
                if (field == null || !allowed.contains(field))
                    throw deny("handoff page operation is not permitted");
            }
            List<String> checkedAggregates = new ArrayList<>();
            if (aggregates != null) {
                for (String spec : aggregates) {
                    if (spec == null || spec.isBlank()) continue;
                    String field = spec;
                    String op = "sum";
                    int colon = spec.lastIndexOf(':');
                    if (colon >= 0) {
                        field = spec.substring(0, colon);
                        op = spec.substring(colon + 1).toLowerCase();
                    }
                    if (!"__count".equals(field) && !allowed.contains(field))
                        throw deny("handoff page operation is not permitted");
                    if (!AGGREGATE_OPS.contains(op))
                        throw deny("handoff page operation is not permitted");
                    checkedAggregates.add(spec);
                }
            }
            List<Object> effective = grantDomain(ctx, model, "read_group", domain);
            String checkedOrder = checkOrder(ctx, model, "read_group", order);
            Query query = new Query(effective, checkedOrder,
                    offset == null ? 0 : offset, limit, null);
            return ctx.env.readGroup(model, query, groups, checkedAggregates);
        });
    }

    public static List<Map<String, Object>> nameSearch(Env caller, int pageId, String model,
                                                       String needle, List<Object> domain,
                                                       Integer limit, String operator,
                                                       Instant now) throws Exception {
        return run(caller, pageId, "name_search", model, "name_search", now, ctx -> {
            requireGrant(ctx, model, "name_search");
            Model m = ctx.env.reg.model(model);
            Set<String> allowed = allowedReadFields(ctx, model, "name_search");
            if (m.recName == null || m.recName.isBlank()
                    || (!"display_name".equals(m.recName) && !allowed.contains(m.recName)))
                throw deny("handoff page operation is not permitted");
            List<Object> effective = grantDomain(ctx, model, "name_search", domain);
            int effectiveLimit = limit == null ? 0 : limit;
            if (effectiveLimit < 0) throw deny("handoff page operation is not permitted");
            return ctx.env.nameSearch(model, needle, effective, effectiveLimit, operator);
        });
    }

    public static List<Object> nameCreate(Env caller, int pageId, String model, String name,
                                          Instant now) throws Exception {
        return run(caller, pageId, "name_create", model, "name_create", now, ctx -> {
            requireGrant(ctx, model, "name_create");
            Model m = ctx.env.reg.model(model);
            if (m.recName == null || m.recName.isBlank())
                throw deny("handoff page operation is not permitted");
            checkWriteFields(ctx, model, "name_create",
                    Map.of(m.recName, name == null ? "" : name));
            List<Object> created = ctx.env.nameCreate(model, name);
            int id = created.isEmpty() ? 0 : HandoffPageService.intOf(created.get(0));
            if (id > 0) checkIdAllowed(ctx, model, "name_create", id);
            return created;
        });
    }

    public static Map<String, Object> defaultGet(Env caller, int pageId, String model,
                                                 List<String> fields, Instant now)
            throws Exception {
        return run(caller, pageId, "default_get", model, "default_get", now, ctx -> {
            requireGrant(ctx, model, "default_get");
            Set<String> allowed = allowedReadFields(ctx, model, "default_get");
            Map<String, Object> all = ctx.env.defaultGet(model, fields);
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : all.entrySet())
                if (allowed.contains(entry.getKey())) out.put(entry.getKey(), entry.getValue());
            return out;
        });
    }

    public static Map<String, Object> onchange(Env caller, int pageId, String model,
                                               List<Integer> ids, Map<String, Object> changes,
                                               List<String> fieldNames,
                                               Map<String, Object> fieldsSpec, Instant now)
            throws Exception {
        return run(caller, pageId, "onchange", model, "onchange", now, ctx -> {
            requireGrant(ctx, model, "onchange");
            List<Integer> requested = ids == null ? List.of() : ids;
            if (!requested.isEmpty()) checkIdsAllowed(ctx, model, "onchange", requested);
            Set<String> allowed = allowedReadFields(ctx, model, "onchange");
            Map<String, Object> input = changes == null ? Map.of() : changes;
            for (String key : input.keySet())
                if (key == null || !allowed.contains(key))
                    throw deny("handoff page operation is not permitted");
            Map<String, Object> result = new OnchangeService(ctx.env.store, ctx.env.acl)
                    .evaluate(ctx.env, model, requested, input, fieldNames, fieldsSpec);
            Map<String, Object> out = new LinkedHashMap<>();
            if (result.get("value") instanceof Map<?, ?> value)
                out.put("value", filterKeys(value, allowed));
            else
                out.put("value", Map.of());
            if (result.get("warning") instanceof Map<?, ?> warning)
                out.put("warning", warning);
            if (result.get("domain") instanceof Map<?, ?> domain)
                out.put("domain", filterKeys(domain, allowed));
            return out;
        });
    }

    public static Object invoke(Env caller, int pageId, String model, List<Integer> ids,
                                String method, List<Object> args, Map<String, Object> kwargs,
                                Instant now) throws Exception {
        return run(caller, pageId, "call", model, "call", now, ctx -> {
            requireGrant(ctx, model, "call");
            checkMethod(model, method);
            Model m = ctx.env.reg.model(model);
            if (m != null && m.privateMethods.contains(method))
                throw deny("handoff page operation is not permitted");
            List<Integer> requested = ids == null ? List.of() : ids;
            if (!requested.isEmpty()) checkIdsAllowed(ctx, model, "call", requested);
            Map<String, Object> named = kwargs == null ? Map.of() : kwargs;
            for (String key : named.keySet())
                if (FORBIDDEN_KWARGS.contains(key))
                    throw deny("handoff page operation is not permitted");
            try (Env.WriteRecorder ignored = ctx.env.recordWrites(
                    (effectModel, operation, effectIds, fields) ->
                            checkEffect(ctx, effectModel, operation, effectIds, fields))) {
                return ctx.env.invokeKw(model, requested, method,
                        args == null ? List.of() : args, named);
            }
        });
    }

    /** Executes explicitly granted server actions in the bound operator environment. */
    public static Object serverAction(Env caller, int pageId, List<Integer> actionIds,
                                      Map<String, Object> context, Instant now) throws Exception {
        return run(caller, pageId, "server_action", SERVER_ACTION_MODEL, "server_action", now,
                ctx -> {
            if (actionIds == null || actionIds.isEmpty())
                throw deny("handoff page operation is not permitted");
            for (int id : actionIds)
                if (id <= 0) throw deny("handoff page operation is not permitted");
            requireServerActionGrant(ctx);
            checkIdsAllowed(ctx, SERVER_ACTION_MODEL, "server_action", actionIds);
            Map<String, Object> requested = context == null ? Map.of() : context;
            for (String key : requested.keySet())
                if (key == null || FORBIDDEN_KWARGS.contains(key))
                    throw deny("handoff page operation is not permitted");
            Object last = null;
            try (Env.WriteRecorder ignored = ctx.env.recordWrites(
                    (effectModel, operation, effectIds, fields) ->
                            checkEffect(ctx, effectModel, operation, effectIds, fields))) {
                for (int id : actionIds) {
                    String targetModel = str(ctx.env.read(SERVER_ACTION_MODEL, id, "model_name"));
                    Map<String, Object> effective = new LinkedHashMap<>();
                    if (targetModel != null && !targetModel.isBlank()) {
                        if (forbiddenModel(targetModel)
                                || !ctx.grant.coversModel(targetModel, companyId(ctx))
                                || !ctx.grant.allows(targetModel, grantAction(targetModel, "call"),
                                        companyId(ctx)))
                            throw deny("handoff page operation is not permitted");
                        String activeModel = str(requested.get("active_model"));
                        if (activeModel != null && !activeModel.isBlank()
                                && !activeModel.equals(targetModel))
                            throw deny("handoff page operation is not permitted");
                        effective.put("active_model", targetModel);
                        List<Integer> activeIds = serverActionIds(requested);
                        if (!activeIds.isEmpty()) {
                            checkIdsAllowed(ctx, targetModel, "call", activeIds);
                            effective.put("active_ids", activeIds);
                            effective.put("active_id", activeIds.get(0));
                        }
                    } else if (requested.containsKey("active_model")
                            || requested.containsKey("active_ids")
                            || requested.containsKey("active_id")) {
                        throw deny("handoff page operation is not permitted");
                    }
                    Object result = ServerActionService.execute(ctx.env, id, effective);
                    if (result != null) last = result;
                }
                return last;
            }
        });
    }

    /** Operator self-revocation of the bound published page. */
    public static boolean revokeSelf(Env caller, int pageId, String reason, Instant now)
            throws Exception {
        open(caller, pageId, "revoke", now);
        HandoffPageService.revoke(caller, pageId, reason, now);
        return true;
    }

    /** Bound-operator completion through the operator-scoped authority. */
    public static Map<String, Object> complete(Env caller, int pageId,
                                               Map<String, Object> payload, Instant now)
            throws Exception {
        Context ctx = open(caller, pageId, "complete", now);
        return HandoffPageService.complete(ctx.env, pageId, payload, now);
    }

    private static Context open(Env caller, int pageId, String operation, Instant now)
            throws Exception {
        if (caller == null) throw new IllegalArgumentException("handoff page is not available");
        if (pageId <= 0 || caller.reg.model(AiHandoffDefs.PAGE) == null
                || !caller.recordExists(AiHandoffDefs.PAGE, pageId)) {
            throw new IllegalArgumentException("handoff page is not available");
        }
        Map<String, Object> row = HandoffPageService.loadPage(caller.sudo(), pageId);
        int operatorUid = HandoffPageService.intOf(row.get("operator_user_id"));
        if (caller.uid == Env.SUPERUSER_ID || caller.uid != operatorUid) {
            HandoffPageService.denied(caller, pageId, caller.uid, operation,
                    "operator mismatch", now);
            throw new IllegalArgumentException("handoff page is not available");
        }
        try {
            HandoffPageService.validateOperator(caller.sudo(), operatorUid,
                    HandoffPageService.intOf(row.get("operator_identity_id")));
        } catch (IllegalArgumentException e) {
            HandoffPageService.denied(caller, pageId, caller.uid, operation,
                    "operator binding is unavailable", now);
            throw new IllegalArgumentException("handoff page is not available");
        }
        if (!"published".equals(HandoffPageService.str(row.get("state")))) {
            HandoffPageService.denied(caller, pageId, caller.uid, operation,
                    "page is not published", now);
            throw new IllegalArgumentException("handoff page is not available");
        }
        Map<String, Object> resolved = HandoffPageService.resolveVersion(caller.sudo(), row,
                pageId);
        HandoffGrant grant;
        try {
            grant = HandoffGrant.parse(HandoffPageService.str(resolved.get("grant_json")));
        } catch (IllegalArgumentException e) {
            HandoffPageService.denied(caller, pageId, caller.uid, operation,
                    "page grant is unavailable", now);
            throw new IllegalArgumentException("handoff page is not available");
        }
        return new Context(caller.withUser(operatorUid), pageId, resolved, grant, operatorUid,
                HandoffPageService.intOf(resolved.get("version")));
    }

    private static <T> T run(Env caller, int pageId, String operation, String model,
                             String action, Instant now, Work<T> work) throws Exception {
        try {
            Context ctx = open(caller, pageId, operation, now);
            return caller.inTransaction(() -> {
                T result = work.run(ctx);
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("operation", operation);
                if (model != null) extra.put("model", model);
                if (action != null) extra.put("action", action);
                HandoffPageService.appendAudit(caller, pageId, ctx.version, "operation",
                        "success", ctx.operatorUid, ctx.operatorUid, null, null, null,
                        extra, now);
                return result;
            });
        } catch (Exception e) {
            String reason = e.getMessage() == null ? "operation denied" : e.getMessage();
            HandoffPageService.denied(caller, pageId, caller == null ? 0 : caller.uid,
                    operation, reason, now);
            throw e;
        }
    }

    private static IllegalArgumentException deny(String message) {
        return new IllegalArgumentException(message);
    }

    /**
     * Validates one create, write or unlink performed by invoked business code
     * against the page grant: the target model, action, fields, related models
     * and record domain must all be granted, and control or forbidden models
     * are always rejected.
     */
    private static void checkEffect(Context ctx, String model, String action,
                                    Collection<Integer> ids, Set<String> fields) {
        if (model == null || model.isBlank() || action == null
                || (!"create".equals(action) && !"write".equals(action)
                    && !"unlink".equals(action))
                || forbiddenModel(model) || CONTROL_WRITE_MODELS.contains(model)
                || ctx.env.reg.model(model) == null)
            throw deny("handoff page operation is not permitted");
        String grantedAction = grantAction(model, action);
        if (!ctx.grant.coversModel(model, companyId(ctx))
                || !ctx.grant.allows(model, grantedAction, companyId(ctx)))
            throw deny("handoff page operation is not permitted");
        Set<String> restricted = ctx.grant.fields(model, grantedAction);
        Model m = ctx.env.reg.model(model);
        for (String field : fields == null ? Set.<String>of() : fields) {
            if (restricted != null && !restricted.contains(field))
                throw deny("handoff page operation is not permitted");
            FieldDef fd = m.fields.get(field);
            if (fd != null && relational(fd) && !relationAllowedWrite(ctx, fd, action))
                throw deny("handoff page operation is not permitted");
        }
        if (ids == null || ids.isEmpty()) return;
        try {
            checkIdsAllowed(ctx, model, action, new ArrayList<>(ids));
        } catch (RuntimeException e) {
            throw deny("handoff page operation is not permitted");
        }
    }

    /** Attachment operations require the dedicated {@code attachment} grant action. */
    private static String grantAction(String model, String action) {
        return ATTACHMENT_MODEL.equals(model) ? "attachment" : action;
    }

    private static void requireServerActionGrant(Context ctx) {
        if (ctx.env.reg.model(SERVER_ACTION_MODEL) == null)
            throw deny("handoff page operation is not permitted");
        if (!ctx.grant.allows(SERVER_ACTION_MODEL, "server_action", companyId(ctx)))
            throw deny("handoff page operation is not permitted");
    }

    private static List<Integer> serverActionIds(Map<String, Object> context) {
        List<Integer> out = new ArrayList<>();
        Object raw = context.get("active_ids");
        if (raw instanceof List<?> list) {
            for (Object value : list) {
                if (!(value instanceof Number n))
                    throw deny("handoff page operation is not permitted");
                out.add(n.intValue());
            }
        } else if (raw != null) {
            throw deny("handoff page operation is not permitted");
        }
        Object single = context.get("active_id");
        if (single instanceof Number n) {
            if (!out.contains(n.intValue())) out.add(n.intValue());
        } else if (single != null) {
            throw deny("handoff page operation is not permitted");
        }
        return out;
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static void requireGrant(Context ctx, String model, String action) {
        if (model == null || model.isBlank() || !MODEL_NAME.matcher(model).matches())
            throw deny("handoff page operation is not permitted");
        if (forbiddenModel(model))
            throw deny("handoff page operation is not permitted");
        if (ctx.env.reg.model(model) == null)
            throw deny("handoff page operation is not permitted");
        if (!ctx.grant.allows(model, grantAction(model, action), companyId(ctx)))
            throw deny("handoff page operation is not permitted");
    }

    private static boolean forbiddenModel(String model) {
        if (model.equals("ai.agent") || model.startsWith("ai.agent.")) return true;
        if (model.equals("ai.provider") || model.startsWith("ai.provider.")) return true;
        if (model.startsWith("ir.model") || model.startsWith("ir.module")) return true;
        if (model.equals("ir.rule") || model.startsWith("ir.actions")
                || model.startsWith("ir.ui.") || model.equals("ir.cron")
                || model.equals("ir.config_parameter") || model.equals("ir.logging"))
            return true;
        if (model.equals("jodoo") || model.startsWith("jodoo.")) return true;
        if (model.equals("webhook") || model.startsWith("webhook.")) return true;
        return false;
    }

    private static int companyId(Context ctx) {
        try {
            return ctx.env.company();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static boolean hasCompanyField(Model m) {
        return m != null && m.fields.containsKey("company_id");
    }

    private static List<Object> grantDomain(Context ctx, String model, String action,
                                            List<Object> callerDomain) {
        Model m = ctx.env.reg.model(model);
        List<List<Object>> domains = ctx.grant.domains(model, grantAction(model, action),
                hasCompanyField(m));
        List<Object> out = new ArrayList<>();
        if (callerDomain != null) out.addAll(callerDomain);
        if (domains.isEmpty()) return out;
        Set<Integer> allowed = null;
        for (List<Object> domain : domains) {
            Set<Integer> found = new LinkedHashSet<>(ctx.env.search(model, domain));
            if (allowed == null) allowed = found;
            else allowed.retainAll(found);
        }
        List<Integer> ids = allowed == null ? List.of() : new ArrayList<>(allowed);
        out.add(List.of("id", "in", ids));
        return out;
    }

    private static void checkIdsAllowed(Context ctx, String model, String action,
                                        List<Integer> ids) {
        Model m = ctx.env.reg.model(model);
        List<List<Object>> domains = ctx.grant.domains(model, grantAction(model, action),
                hasCompanyField(m));
        ctx.env.read(model, ids, List.of("id"));
        if (domains.isEmpty()) return;
        Set<Integer> allowed = null;
        for (List<Object> domain : domains) {
            Set<Integer> found = new LinkedHashSet<>(ctx.env.search(model, domain));
            if (allowed == null) allowed = found;
            else allowed.retainAll(found);
        }
        for (int id : ids)
            if (allowed == null || !allowed.contains(id))
                throw deny("handoff page operation is not permitted");
    }

    private static void checkIdAllowed(Context ctx, String model, String action, int id) {
        checkIdsAllowed(ctx, model, action, List.of(id));
    }

    private static Set<String> allowedReadFields(Context ctx, String model, String action) {
        Model m = ctx.env.reg.model(model);
        Set<String> restricted = ctx.grant.fields(model, grantAction(model, action));
        Set<String> out = new LinkedHashSet<>();
        for (String field : m.fieldOrder()) {
            if (restricted != null && !restricted.contains(field)) continue;
            FieldDef fd = m.fields.get(field);
            if (fd != null && relational(fd) && !relationAllowedRead(ctx, fd))
                continue;
            out.add(field);
        }
        return out;
    }

    private static List<String> readFields(Context ctx, String model, String action,
                                           List<String> requested) {
        Model m = ctx.env.reg.model(model);
        Set<String> allowed = allowedReadFields(ctx, model, action);
        List<String> source = requested == null || requested.isEmpty()
                ? m.fieldOrder() : requested;
        List<String> out = new ArrayList<>();
        for (String field : source) {
            if (field == null) continue;
            if (field.equals("id")) {
                if (!out.contains("id")) out.add("id");
                continue;
            }
            if (!allowed.contains(field)) continue;
            if (!out.contains(field)) out.add(field);
        }
        if (out.isEmpty()) out.add("id");
        return out;
    }

    private static void checkWriteFields(Context ctx, String model, String action,
                                         Map<String, Object> vals) {
        if (vals == null) throw deny("handoff page operation is not permitted");
        Model m = ctx.env.reg.model(model);
        if (CONTROL_WRITE_MODELS.contains(model))
            throw deny("handoff page operation is not permitted");
        Set<String> restricted = ctx.grant.fields(model, grantAction(model, action));
        for (String key : vals.keySet()) {
            if (key == null || key.equals("id")) throw deny("handoff page operation is not permitted");
            if (restricted != null && !restricted.contains(key))
                throw deny("handoff page operation is not permitted");
            FieldDef fd = m.fields.get(key);
            if (fd != null && relational(fd) && !relationAllowedWrite(ctx, fd, action))
                throw deny("handoff page operation is not permitted");
        }
    }

    private static boolean relational(FieldDef fd) {
        if (fd == null || fd.comodel == null || fd.comodel.isBlank()) return false;
        return fd.type == FieldType.MANY2ONE || fd.type == FieldType.ONE2MANY
                || fd.type == FieldType.MANY2MANY;
    }

    private static boolean relationAllowedRead(Context ctx, FieldDef fd) {
        return ctx.grant.allows(fd.comodel, grantAction(fd.comodel, "read"), companyId(ctx));
    }

    private static boolean relationAllowedWrite(Context ctx, FieldDef fd, String action) {
        if (fd.type == FieldType.MANY2ONE)
            return ctx.grant.allows(fd.comodel, grantAction(fd.comodel, "read"), companyId(ctx));
        return ctx.grant.allows(fd.comodel, grantAction(fd.comodel, "write"), companyId(ctx))
                || ctx.grant.allows(fd.comodel, grantAction(fd.comodel, "create"), companyId(ctx));
    }

    private static String checkOrder(Context ctx, String model, String action, String order) {
        if (order == null || order.isBlank()) return null;
        Set<String> allowed = allowedReadFields(ctx, model, action);
        Model m = ctx.env.reg.model(model);
        for (String raw : order.split(",")) {
            String term = raw.trim();
            if (term.isEmpty()) throw deny("handoff page operation is not permitted");
            String field = term.split("\\s+")[0];
            if (field.equals("id")) continue;
            if (field.contains(".") || !allowed.contains(field))
                throw deny("handoff page operation is not permitted");
            FieldDef fd = m.fields.get(field);
            if (fd != null && relational(fd))
                throw deny("handoff page operation is not permitted");
        }
        return order;
    }

    private static void checkMethod(String model, String method) {
        if (method == null || !METHOD_NAME.matcher(method).matches()
                || method.startsWith("_") || FORBIDDEN_METHODS.contains(method))
            throw deny("handoff page operation is not permitted");
    }

    private static String groupBaseField(String spec) {
        if (spec == null || spec.isBlank()) return null;
        int cut = spec.indexOf(':');
        if (cut < 0) cut = spec.indexOf('.');
        String field = cut > 0 ? spec.substring(0, cut) : spec;
        return field.isBlank() ? null : field;
    }

    private static Map<String, Object> filterKeys(Map<?, ?> source, Set<String> allowed) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (allowed.contains(key)) out.put(key, entry.getValue());
        }
        return out;
    }
}
