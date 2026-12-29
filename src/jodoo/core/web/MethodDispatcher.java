package jodoo.core.web;

import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AgentSkillService;
import jodoo.core.bus.BusDefs;
import jodoo.core.bus.BusService;
import jodoo.core.config.ServerConfig;
import jodoo.core.expr.Values;
import jodoo.core.ir.ActionService;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.SequenceService;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.model.ModelApiSchema;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.CrudMethods;
import jodoo.core.orm.CsvService;
import jodoo.core.orm.Env;
import jodoo.core.orm.I18nService;
import jodoo.core.orm.PrecisionService;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.orm.XlsxService;
import jodoo.core.res.CurrencyService;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared Odoo-style model method dispatch used by both public transports:
 * JSON-RPC {@code call_kw} ({@code /jsonrpc}) and the web dataset
 * {@code call_kw} endpoint ({@code /web/dataset/call_kw}).
 *
 * <p>Transport adapters own request parsing, authentication, response
 * envelopes and HTTP headers; this class owns model/method dispatch:
 * CRUD method overrides, search/query parsing, sequence, XML-ID, i18n,
 * agent, import/export helpers and the fallback to declared model or record
 * methods through {@link Env#invoke}.</p>
 */
public final class MethodDispatcher {
    private final AccessControl acl;
    private final OnchangeService onchange;
    private ServerConfig aiConfig = ServerConfig.defaults();
    private BusService bus;

    public MethodDispatcher(AccessControl acl, OnchangeService onchange) {
        if (onchange == null) throw new IllegalArgumentException("onchange service is required");
        this.acl = acl;
        this.onchange = onchange;
    }

    public void setBus(BusService bus) { this.bus = bus; }

    public void setAiConfig(ServerConfig config) { if (config != null) aiConfig = config; }

    /**
     * Applies @Private and @Readonly method metadata at the RPC boundary:
     * private methods are rejected and readonly methods run in a read-only
     * environment view sharing the caller's transaction state.
     */
    public static Env rpcEnvironment(Env env, String model, String method) {
        Model target = env.reg.model(model);
        if (target == null) return env;
        String name = CrudMethods.canonicalName(method);
        if (target.isPrivate(name))
            throw new IllegalArgumentException(model + "." + name
                    + " is private and cannot be called via RPC");
        return target.isReadonly(name) ? env.readOnly() : env;
    }

    public Object dispatch(Env env, String model, String method, List<?> args,
                           Map<String, Object> kw) throws Exception {
        env = rpcEnvironment(env, model, method);
        method = CrudMethods.canonicalName(method);
        return switch (method) {
            case "search_read" -> {
                Query q = queryOf(kw, args);
                List<String> fields = kw.containsKey("fields") ? strings(kw.get("fields"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, fields, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.searchRead(model, q, fields) : over;
            }
            case "search" -> {
                Query q = queryOf(kw, args);
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.search(model, q) : over;
            }
            case "search_count" -> {
                Query q = queryOf(kw, args);
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.searchCount(model, q) : over;
            }
            case "read_group", "_read_group" -> {
                Query q = queryOf(kw, args);
                List<String> groupBy = kw.containsKey("groupby") ? strings(kw.get("groupby"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                List<String> aggregates = kw.containsKey("aggregates") ? strings(kw.get("aggregates"))
                        : (args.size() > 2 ? strings(args.get(2)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        groupBy, aggregates, q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.readGroup(model, q, groupBy, aggregates) : over;
            }
            case "formatted_read_group" -> {
                Query q = queryOf(kw, args);
                List<String> groupBy = kw.containsKey("groupby") ? strings(kw.get("groupby"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                List<String> aggregates = kw.containsKey("aggregates") ? strings(kw.get("aggregates"))
                        : (args.size() > 2 ? strings(args.get(2)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        groupBy, aggregates, q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.formattedReadGroup(model, q, groupBy, aggregates) : over;
            }
            case "formatted_read_grouping_sets" -> {
                Query q = queryOf(kw, args);
                List<List<String>> sets = kw.containsKey("groupby")
                        ? CrudMethods.groupingSets(kw.get("groupby"))
                        : (args.size() > 1 ? CrudMethods.groupingSets(args.get(1)) : List.of());
                List<String> aggregates = kw.containsKey("aggregates") ? strings(kw.get("aggregates"))
                        : (args.size() > 2 ? strings(args.get(2)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        sets, aggregates, q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.formattedReadGroupingSets(model, q, sets, aggregates) : over;
            }
            case "name_get" -> {
                List<Integer> ids = ints(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                yield over == CrudMethods.PASSTHROUGH ? env.nameGet(model, ids) : over;
            }
            case "name_search" -> {
                String operator = args.size() > 3 && args.get(3) != null
                        ? str(args.get(3)) : str(kw.get("operator"));
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        str(args.get(0)), asList(args, 1),
                        args.size() > 2 ? ((Number) args.get(2)).intValue() : 0, operator);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.nameSearch(model, str(args.get(0)), asList(args, 1),
                                args.size() > 2 ? ((Number) args.get(2)).intValue() : 0, operator) : over;
            }
            case "default_get" -> {
                List<String> fields = args.isEmpty() ? List.of() : strings(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, List.of(), fields);
                yield over == CrudMethods.PASSTHROUGH ? env.defaultGet(model, fields)
                        : CrudMethods.mapOf("default_get", over);
            }
            case "name_create" -> {
                String name = args.isEmpty() ? null : str(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, List.of(), name);
                yield over == CrudMethods.PASSTHROUGH ? env.nameCreate(model, name) : over;
            }
            case "copy" -> {
                List<Integer> ids = args.isEmpty() ? List.of() : ints(args.get(0));
                Map<String, Object> defaults = args.size() > 1 ? asMap(args.get(1)) : Map.of();
                Object over = CrudMethods.invoke(env, model, method, ids, defaults);
                yield over == CrudMethods.PASSTHROUGH ? env.copy(model, ids, defaults) : over;
            }
            case "create_multi" -> {
                if (args.isEmpty()) throw new IllegalArgumentException(
                        "create_multi expects a list of value maps");
                List<Map<String, Object>> maps = batchMaps(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, List.of(), maps);
                yield over == CrudMethods.PASSTHROUGH ? env.createMulti(model, maps)
                        : CrudMethods.idList("create_multi", over);
            }
            case "next_by_code" -> SequenceService.nextByCode(env,
                    args.isEmpty() ? str(kw.get("code")) : str(args.get(0)));
            case "next_by_id" -> SequenceService.nextById(env,
                    ((Number) (args.isEmpty() ? kw.get("id") : args.get(0))).intValue());
            case "precision_get", "get_precision" -> {
                Object name = kw.get("name");
                if (name == null && args.size() >= 2 && args.get(0) instanceof List<?> l && l.isEmpty())
                    name = args.get(1);
                else if (name == null && !args.isEmpty() && !(args.get(0) instanceof List<?>))
                    name = args.get(0);
                yield PrecisionService.getPrecision(env, name == null ? null : str(name));
            }
            case "onchange" -> {
                List<Integer> ids = List.of();
                Map<String, Object> changes;
                Object rawFields;
                Map<String, Object> spec;
                boolean canonical = args.size() >= 4
                        || (args.size() >= 2 && idList(args.get(0))
                                && args.get(1) instanceof Map<?, ?>);
                if (canonical) {
                    ids = args.isEmpty() || args.get(0) == null ? List.of() : ints(args.get(0));
                    changes = args.size() > 1 ? asMap(args.get(1)) : Map.of();
                    rawFields = args.size() > 2 ? args.get(2) : null;
                    spec = args.size() > 3 ? asMap(args.get(3)) : Map.of();
                } else {
                    changes = args.isEmpty() ? Map.of() : asMap(args.get(0));
                    rawFields = args.size() > 1 ? args.get(1) : null;
                    spec = args.size() > 2 ? asMap(args.get(2)) : Map.of();
                }
                List<String> fieldNames = rawFields instanceof List<?> l
                        ? strings(l) : jodoo.core.orm.OnchangeService.fieldNames(rawFields);
                yield onchange.evaluate(env, model, ids, changes, fieldNames, spec);
            }
            case "onchange_batch" -> {
                List<?> rawRecords = args.isEmpty() ? List.of()
                        : (args.get(0) instanceof List<?> l ? l : List.of(args.get(0)));
                List<String> fieldNames = args.size() > 1 && args.get(1) instanceof List<?> l
                        ? strings(l)
                        : (args.size() > 1 && args.get(1) != null
                                ? jodoo.core.orm.OnchangeService.fieldNames(args.get(1)) : List.of());
                Map<String, Object> spec = args.size() > 2 ? asMap(args.get(2)) : Map.of();
                List<Map<String, Object>> results = new ArrayList<>();
                for (Object record : rawRecords) {
                    Map<String, Object> row = asMap(record);
                    List<Integer> ids = row.get("id") instanceof Number n && n.intValue() > 0
                            ? List.of(n.intValue()) : List.of();
                    results.add(onchange.evaluate(env, model, ids, row, fieldNames, spec));
                }
                yield results;
            }
            case "web_read" -> {
                List<Integer> ids = args.isEmpty() ? List.of() : ints(args.get(0));
                Map<String, Object> spec = args.size() > 1 ? asMap(args.get(1))
                        : (kw.get("specification") instanceof Map<?, ?> m ? asMap(m) : Map.of());
                yield webRead(env, model, ids, spec, 0);
            }
            case "web_search_read" -> {
                Query q = queryOf(kw, args);
                int total = env.searchCount(model, q);
                List<Integer> ids = env.search(model, q);
                Map<String, Object> spec = kw.get("specification") instanceof Map<?, ?> m
                        ? asMap(m) : Map.of();
                if (spec.isEmpty() && kw.get("fields") instanceof List<?> fieldsList) {
                    Map<String, Object> generated = new LinkedHashMap<>();
                    for (String f : strings(fieldsList)) generated.put(f, Map.of());
                    spec = generated;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("records", webRead(env, model, ids, spec, 0));
                out.put("length", total);
                yield out;
            }
            case "web_read_group" -> {
                Query q = queryOf(kw, args);
                List<String> groupBy = args.size() > 1 ? strings(args.get(1))
                        : strings(kw.get("groupby"));
                List<String> aggregates = args.size() > 2 ? strings(args.get(2))
                        : strings(kw.get("aggregates"));
                List<Map<String, Object>> groups = env.readGroup(model, q, groupBy, aggregates);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("groups", groups);
                out.put("length", groups.size());
                yield out;
            }
            case "web_save", "web_save_multi" -> {
                List<Map<String, Object>> valsList = new ArrayList<>();
                Object raw = args.isEmpty() ? List.of() : args.get(0);
                if (raw instanceof List<?> l) {
                    for (Object item : l) if (item instanceof Map<?, ?>) valsList.add(asMap(item));
                } else if (raw instanceof Map<?, ?>) {
                    valsList.add(asMap(raw));
                }
                Map<String, Object> spec = args.size() > 1 ? asMap(args.get(1))
                        : (kw.get("specification") instanceof Map<?, ?> m ? asMap(m) : Map.of());
                List<Integer> savedIds = new ArrayList<>();
                for (Map<String, Object> vals : valsList) {
                    Map<String, Object> data = new LinkedHashMap<>(vals);
                    Object rawId = data.remove("id");
                    Integer id = rawId instanceof Number n && n.intValue() > 0
                            ? n.intValue() : null;
                    if (id == null) {
                        Object created = env.create(model, data);
                        if (created instanceof Number n) id = n.intValue();
                        else throw new IllegalArgumentException("create did not return an id");
                    } else if (!data.isEmpty()) {
                        env.write(model, List.of(id), data);
                    }
                    savedIds.add(id);
                }
                yield webRead(env, model, savedIds, spec, 0);
            }
            case "web_unlink" -> {
                List<Integer> ids = args.isEmpty() ? List.of() : ints(args.get(0));
                if (!ids.isEmpty()) env.unlink(model, ids);
                yield true;
            }
            case "has_group" -> {
                int userId = args.size() > 0 && args.get(0) instanceof Number n
                        ? n.intValue() : env.uid;
                Object group = args.size() > 1 ? args.get(1) : kw.get("group");
                if (userId == Env.SUPERUSER_ID) yield true;
                if (group instanceof Number n)
                    yield GroupService.hasGroup(env, userId, n.intValue());
                yield GroupService.hasGroup(env, userId, str(group));
            }
            case "has_access" -> {
                List<Integer> ids = args.isEmpty() ? List.of() : ints(args.get(0));
                String operation = args.size() > 1 ? str(args.get(1)) : str(kw.get("operation"));
                if (operation == null || operation.isBlank()) operation = "read";
                boolean allowed = true;
                if (acl != null && env.uid != Env.SUPERUSER_ID) {
                    try {
                        acl.checkModel(env, model, operation);
                        if (!ids.isEmpty()) acl.checkRecords(env, model, ids, operation);
                    } catch (AccessError denied) {
                        allowed = false;
                    }
                }
                yield allowed;
            }
            case "send_notification" -> {
                if (bus == null || !BusDefs.BUS.equals(model))
                    throw new IllegalArgumentException("unknown method " + model + "." + method);
                List<Integer> targets = args.isEmpty() ? List.of() : ints(args.get(0));
                String notification = args.size() > 1 ? str(args.get(1)) : str(kw.get("notification"));
                yield bus.sendNotification(env, targets, notification).stream()
                        .map(BusService.BusMessage::toMap).toList();
            }
            case "browse" -> ints(args.get(0));
            case "read" -> {
                List<Integer> ids = ints(args.get(0));
                List<String> fields = args.size() > 1 ? strings(args.get(1))
                        : env.reg.model(model).fieldOrder();
                Object over = CrudMethods.invoke(env, model, method, ids, ids, fields);
                if (over != CrudMethods.PASSTHROUGH) yield over;
                yield env.read(model, ids, fields);
            }
            case "ref" -> XmlIds.ref(env, str(args.get(0))).toMap();
            case "xmlid_to_res_id" -> XmlIds.refId(env, str(args.get(0)));
            case "xmlid_to_res_model_res_id", "get_object_reference" ->
                    args.size() > 1
                            ? XmlIds.objectReference(env, str(args.get(0)) + "." + str(args.get(1)))
                            : XmlIds.objectReference(env, str(args.get(0)));
            case "get_xml_id" -> XmlIds.externalId(env, str(args.get(0)),
                    args.size() > 1 ? ((Number) args.get(1)).intValue() : 0);
            case "register_xmlid" -> XmlIds.register(env, str(args.get(0)), str(args.get(1)),
                    ((Number) args.get(2)).intValue(), args.size() > 3 && Values.bool(args.get(3))).toMap();
            case "unlink_xmlid" -> XmlIds.unlink(env, str(args.get(0)));
            case "create" -> {
                if (XmlIds.MODEL.equals(model)) yield createXmlId(env, asMap(args.get(0)));
                Object first = args.isEmpty() ? null : args.get(0);
                if (first instanceof List<?>) {
                    List<Map<String, Object>> maps = batchMaps(first);
                    Object over = CrudMethods.invoke(env, model, "create_multi", List.of(), maps);
                    yield over == CrudMethods.PASSTHROUGH ? env.createMulti(model, maps)
                            : CrudMethods.idList("create_multi", over);
                }
                if (!(first instanceof Map<?, ?>))
                    throw new IllegalArgumentException(
                            "create expects a value map or a list of value maps");
                Map<String, Object> vals = asMap(first);
                Object over = CrudMethods.invoke(env, model, method, List.of(), vals);
                yield over == CrudMethods.PASSTHROUGH ? env.create(model, vals) : over;
            }
            case "write" -> {
                if (XmlIds.MODEL.equals(model))
                    XmlIds.validateWrite(env, ints(args.get(0)), asMap(args.get(1)));
                List<Integer> ids = ints(args.get(0));
                Object over = XmlIds.MODEL.equals(model) ? CrudMethods.PASSTHROUGH
                        : CrudMethods.invoke(env, model, method, ids, ids, asMap(args.get(1)));
                if (over == CrudMethods.PASSTHROUGH)
                    env.write(model, ids, asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                List<Integer> ids = ints(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                if (over == CrudMethods.PASSTHROUGH) env.unlink(model, ids);
                yield true;
            }
            case "jdm_model_schema" -> ModelApiSchema.schema(env.reg, model);
            case "fields_get" -> {
                Object rawAll = args.size() > 0 ? args.get(0) : kw.get("allfields");
                Object rawAttrs = args.size() > 1 ? args.get(1) : kw.get("attributes");
                List<String> requested = rawAll instanceof List<?> l ? strings(l) : List.of();
                List<String> attributes = rawAttrs instanceof List<?> l ? strings(l) : null;
                Object over = CrudMethods.invoke(env, model, method, List.of(), requested, attributes);
                yield over == CrudMethods.PASSTHROUGH ? env.fieldsGet(model, requested, attributes)
                        : CrudMethods.mapOf("fields_get", over);
            }
            case "load_menus" -> MenuService.loadMenus(env);
            case "load_web_menus" -> MenuService.loadWebMenus(env,
                    args.size() > 0 && jodoo.core.expr.Values.bool(args.get(0)));
            case "get_action" -> args.size() >= 2 && args.get(0) instanceof String s
                    && args.get(1) instanceof Number n
                    ? ActionService.descriptor(env, s, n.intValue())
                    : ActionService.resolve(env, String.valueOf(args.isEmpty() ? "" : args.get(0)));
            case "get_view" -> ViewService.getView(env, model,
                    args.size() > 1 ? String.valueOf(args.get(1)) : "form",
                    args.size() > 2 && args.get(2) instanceof Number n ? n.intValue() : null);
            case "get_views" -> ActionService.views(env, ints(args.get(0)).get(0));
            case "ai_agent_run" -> AgentService.start(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("prompt")), aiConfig).toMap();
            case "ai_agent_inspect" -> AgentLoop.inspect(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0);
            case "ai_agent_session_start" -> AgentService.startSession(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("prompt")), aiConfig,
                    str(kw.get("owner")), System.currentTimeMillis()).toMap();
            case "ai_agent_session_advance" -> AgentService.advance(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0, aiConfig,
                    str(kw.get("owner")), System.currentTimeMillis()).toMap();
            case "ai_agent_session_handoff" -> AgentService.handoff(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0, aiConfig,
                    args.size() > 1 ? str(args.get(1)) : str(kw.get("decision")),
                    args.size() > 2 ? str(args.get(2)) : str(kw.get("content")));
            case "ai_agent_session_inspect" -> AgentService.inspectSession(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0);
            case "ai_agent_skill_list" -> AgentSkillService.list(env);
            case "ai_agent_skill_describe" -> AgentSkillService.describe(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("name")));
            case "ai_agent_skill_run" -> AgentService.startSkill(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("skill")),
                    args.size() > 1 ? str(args.get(1)) : str(kw.get("prompt")),
                    aiConfig).toMap();
            case "csv_import" -> CsvService.importCsv(env, model,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("content")),
                    args.size() > 1 && args.get(1) != null && !str(args.get(1)).isEmpty()
                            ? str(args.get(1)).charAt(0) : ',',
                    args.size() > 2 && Values.bool(args.get(2))).toMap();
            case "csv_export" -> CsvService.exportCsv(env, model,
                    args.size() > 0 ? ints(args.get(0)) : List.of(),
                    args.size() > 1 && args.get(1) instanceof List<?> l ? strings(l) : List.of(),
                    args.size() > 2 && args.get(2) != null && !str(args.get(2)).isEmpty()
                            ? str(args.get(2)).charAt(0) : ',');
            case "xlsx_import" -> XlsxService.importXlsx(env, model,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("content")),
                    args.size() > 1 && args.get(1) != null
                            ? Values.bool(args.get(1)) : Values.bool(kw.get("dryRun"))).toMap();
            case "xlsx_export" -> XlsxService.exportXlsx(env, model,
                    args.size() > 0 ? ints(args.get(0)) : List.of(),
                    args.size() > 1 && args.get(1) instanceof List<?> l ? strings(l) : List.of());
            case "load_lang" -> I18nService.loadLang(env,
                    args.size() > 0 ? str(args.get(0)) : null,
                    args.size() > 1 ? str(args.get(1)) : null);
            case "export_terms" -> I18nService.exportTerms(env,
                    args.size() > 0 ? str(args.get(0)) : null);
            case "translate" -> I18nService.gettext(env,
                    args.size() > 0 ? str(args.get(0)) : "");
            case "currency_convert" -> CurrencyService.convert(env,
                    intArg(args, kw, 0, "from_currency", "from"),
                    intArg(args, kw, 1, "to_currency", "to"),
                    doubleArg(args, kw, 2, "amount"),
                    str(args.size() > 3 ? args.get(3) : kw.get("date")),
                    kw.containsKey("company_id") || args.size() > 4
                            ? intOrNull(args.size() > 4 ? args.get(4) : kw.get("company_id")) : null,
                    !Boolean.FALSE.equals(args.size() > 5 ? args.get(5) : kw.get("round")));
            default -> {
                Model target = env.reg.model(model);
                MethodKind kind = target == null
                        ? MethodKind.UNDECLARED : target.methodKind(method);
                Map<String, Object> kwargs = kw == null ? Map.of() : kw;
                if (target != null && !kwargs.isEmpty() && !target.hasKwargs(method))
                    throw new IllegalArgumentException(model + "." + method
                            + " does not accept keyword arguments: " + kwargs.keySet());
                // A declared model-level method consumes no id list: all args are method args.
                if (kind == MethodKind.MODEL)
                    yield env.invokeKw(model, List.of(), method, args, kwargs);
                yield env.invokeKw(model, ints(args.get(0)), method,
                        args.size() > 1 ? args.subList(1, args.size()) : List.of(), kwargs);
            }
        };
    }

    private List<Map<String, Object>> webRead(Env env, String model, List<Integer> ids,
                                              Map<String, Object> spec, int depth) {
        if (ids == null || ids.isEmpty()) return List.of();
        Map<String, Object> fieldsMeta = ModelIntrospector.fieldsGet(env.reg, model);
        Set<String> visible = acl != null && env.uid != Env.SUPERUSER_ID
                ? acl.visibleFields(env, model) : fieldsMeta.keySet();
        Map<String, Object> fields = specFields(spec);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("display_name", displayName(env, model, id));
            if (depth >= 5) { out.add(row); continue; }
            for (Map.Entry<String, Object> e : fields.entrySet()) {
                String field = e.getKey();
                if ("id".equals(field) || "display_name".equals(field)) continue;
                if (!visible.contains(field) || !fieldsMeta.containsKey(field)) continue;
                Map<String, Object> meta = fieldsMeta.get(field) instanceof Map<?, ?> m
                        ? asMap(m) : Map.of();
                String type = String.valueOf(meta.get("type"));
                Object value;
                try { value = env.read(model, id, field); }
                catch (Exception restricted) { continue; }
                if ("many2one".equals(type)) {
                    int relId = value instanceof Number n ? n.intValue() : 0;
                    if (relId <= 0) {
                        row.put(field, false);
                    } else {
                        String rel = str(meta.get("comodel"));
                        String label = rel != null && env.reg.model(rel) != null
                                ? displayName(env, rel, relId) : "#" + relId;
                        row.put(field, List.of(relId, label));
                    }
                } else if ("one2many".equals(type) || "many2many".equals(type)) {
                    String rel = str(meta.get("comodel"));
                    Map<String, Object> sub = subSpec(e.getValue());
                    if (rel == null || env.reg.model(rel) == null) row.put(field, List.of());
                    else row.put(field, webRead(env, rel, Values.idsOf(value), sub, depth + 1));
                } else {
                    row.put(field, value);
                }
            }
            out.add(row);
        }
        return out;
    }

    private static Map<String, Object> specFields(Map<String, Object> spec) {
        if (spec == null) return Map.of();
        if (spec.get("fields") instanceof Map<?, ?> m) return asMap(m);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : spec.entrySet()) {
            if (List.of("fields", "context", "order", "limit", "display_name").contains(e.getKey()))
                continue;
            if (e.getValue() instanceof Map<?, ?>) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static Map<String, Object> subSpec(Object raw) {
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> spec = asMap(m);
            if (spec.get("fields") instanceof Map<?, ?>) return spec;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("fields", spec);
            return out;
        }
        return Map.of();
    }

    private static String displayName(Env env, String model, int id) {
        try {
            Object value = env.read(model, id, "display_name");
            if (value != null) return String.valueOf(value);
        } catch (RuntimeException restricted) { /* fall through to the model,id fallback */ }
        return model + "," + id;
    }

    private static int createXmlId(Env env, Map<String, Object> vals) throws Exception {
        String module = vals.get("module") == null ? XmlIds.MAIN_MODULE : str(vals.get("module"));
        String name = str(vals.get("name"));
        String model = str(vals.get("model"));
        int resId = ((Number) vals.get("res_id")).intValue();
        if (XmlIds.find(env, module + "." + name) != null)
            throw new IllegalArgumentException("duplicate external ID: " + module + "." + name);
        XmlIds.Ref ref = XmlIds.register(env, module, name, model, resId, Values.bool(vals.get("noupdate")));
        if (vals.containsKey("date_init") || vals.containsKey("date_update")) {
            Map<String, Object> dates = new LinkedHashMap<>();
            if (vals.containsKey("date_init")) dates.put("date_init", vals.get("date_init"));
            if (vals.containsKey("date_update")) dates.put("date_update", vals.get("date_update"));
            env.write(XmlIds.MODEL, List.of(ref.rowId()), dates);
        }
        return ref.rowId();
    }

    private static Query queryOf(Map<String, Object> kw, List<?> args) {
        Query q = Query.of();
        if (kw.containsKey("domain")) q = q.domain(domainList(kw.get("domain")));
        else if (!args.isEmpty()) q = q.domain(domainList(args.get(0)));
        if (kw.containsKey("order")) q = q.order(str(kw.get("order")));
        if (kw.get("offset") instanceof Number n) q = q.offset(n.intValue());
        if (kw.get("limit") instanceof Number n) q = q.limit(n.intValue());
        if (kw.containsKey("active_test")) q = q.activeTest(Boolean.TRUE.equals(kw.get("active_test")));
        return q;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> domainList(Object o) {
        if (o == null) return List.of();
        if (o instanceof List<?> l) return (List<Object>) l;
        if (o instanceof String s) {
            Object parsed = Json.parse(s);
            if (parsed instanceof List<?> l) return (List<Object>) l;
            throw new IllegalArgumentException("domain must be a list");
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> batchMaps(Object raw) {
        if (!(raw instanceof List<?> list))
            throw new IllegalArgumentException("create expects a value map or a list of value maps");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map))
                throw new IllegalArgumentException(
                        "create expects a value map or a list of value maps");
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getKey() == null)
                    throw new IllegalArgumentException("create value map key is required");
                copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            out.add(copy);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(List<?> args, int i) {
        return args.size() > i && args.get(i) instanceof List<?> l ? (List<Object>) l : List.of();
    }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }

    private static List<Integer> ints(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }

    private static boolean idList(Object o) {
        if (!(o instanceof List<?> l)) return false;
        for (Object item : l) if (!(item instanceof Number)) return false;
        return true;
    }

    private static int intArg(List<?> args, Map<String, Object> kw, int index,
                              String... keys) {
        Object raw = args.size() > index ? args.get(index) : kw.get(keys[0]);
        if (raw == null) raw = kw.get(keys[keys.length - 1]);
        if (!(raw instanceof Number n))
            throw new IllegalArgumentException("missing or invalid integer argument: " + keys[0]);
        return n.intValue();
    }

    private static double doubleArg(List<?> args, Map<String, Object> kw, int index,
                                    String key) {
        Object raw = args.size() > index ? args.get(index) : kw.get(key);
        if (!(raw instanceof Number n))
            throw new IllegalArgumentException("missing or invalid numeric argument: " + key);
        return n.doubleValue();
    }

    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
