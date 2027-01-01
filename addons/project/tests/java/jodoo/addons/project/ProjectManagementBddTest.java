package jodoo.addons.project;

import jodoo.addons.project.models.ProjectDefs;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.module.ModuleState;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/project/tests/features/project_management.feature. */
public class ProjectManagementBddTest {
    private static final Pattern FIELD_REF = Pattern.compile("<field\\s+name=\"([a-z0-9_]+)\"");

    private static final class Runtime {
        final RegistryManager manager;
        final Store memory;
        final ModuleManager modules;
        final Env installed;
        final WebApp app;
        final AddonRouter router;

        Runtime(RegistryManager manager, Store memory, ModuleManager modules,
                Env installed, WebApp app, AddonRouter router) {
            this.manager = manager;
            this.memory = memory;
            this.modules = modules;
            this.installed = installed;
            this.app = app;
            this.router = router;
        }
    }

    private static Runtime installProject() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.installAuto(modules);
        Env installed = new Env(manager.current(), memory);
        AclService acl = new AclService();
        WebApp app = new WebApp(manager, memory, modules, acl);
        AddonRouter router = new AddonRouter(manager, memory, modules, acl);
        return new Runtime(manager, memory, modules, installed, app, router);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadViews(WebApp app, String model, String views) {
        WebApp.Response r = app.handle("GET", "/web/dataset/load_views",
                "model=" + model + "&views=" + views + "&uid=1");
        eq(model + " load_views status", r.status(), 200);
        Map<String, Object> body = Json.object(r.body());
        Map<String, Object> descriptors = (Map<String, Object>) body.get("views");
        Map<String, Object> fields = (Map<String, Object>) body.get("fields");
        for (String type : views.split(",")) {
            Map<String, Object> descriptor = (Map<String, Object>) descriptors.get(type);
            notNull(model + " missing primary view " + type, descriptor);
            String arch = String.valueOf(descriptor.get("arch"));
            isTrue(!arch.isBlank(), model + " blank arch for " + type);
            Matcher refs = FIELD_REF.matcher(arch);
            while (refs.find()) {
                String field = refs.group(1);
                isTrue(fields != null && fields.containsKey(field),
                        model + " " + type + " references unknown field " + field);
            }
        }
        return body;
    }

    private static Map<String, Object> resultOf(AddonRouter.Result result) {
        Object raw = Json.object(result.body()).get("result");
        if (!(raw instanceof Map<?, ?> map)) throw new AssertionError("expected map result: " + result.body());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) map;
        return out;
    }

    private static int intOf(Object value) { return ((Number) value).intValue(); }

    private static int relation(Env env, String model, int id, String field) {
        return intOf(env.read(model, id, field));
    }

    private static int modelId(Env env, String model) throws Exception {
        List<Map<String, Object>> rows = env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id"));
        if (rows.isEmpty()) throw new IllegalStateException("missing ir.model row: " + model);
        return intOf(rows.get(0).get("id"));
    }

    @Test("Given the project addon package is installed with its project management data and web; when I load the project, service, resource and assignment views, menus and assets; then primary views resolve with real fields and buttons, the Project Management menu groups all modules, demo data creates all five models, and uninstalling withdraws them")
    public void viewsMenusDemoAndUninstall() throws Exception {
        Runtime rt = installProject();
        Env env = rt.installed;
        WebApp app = rt.app;
        var manifest = AddonPackage.manifest("project");
        eq(manifest.version, "2.0");
        eq(manifest.shortDesc, "Projects");
        eq(manifest.sequence, 100);
        eq(ProjectDefs.defs().size(), 8);
        eq(AddonPackage.controllers("project").size(), 27);

        for (String xmlid : List.of(
                "project.view_project_list", "project.view_project_form", "project.view_project_search",
                "project.view_task_list", "project.view_task_form", "project.view_task_search",
                "project.view_task_kanban", "project.view_task_gantt",
                "project.view_service_list", "project.view_service_form", "project.view_service_search",
                "project.view_resource_list", "project.view_resource_form", "project.view_resource_search",
                "project.view_assignment_list", "project.view_assignment_form",
                "project.view_assignment_search",
                "project.action_project_board", "project.action_project_gantt", "project.action_project_task",
                "project.action_project_project",
                "project.action_project_service", "project.action_project_resource", "project.action_project_assignment",
                "project.menu_project", "project.menu_project_board", "project.menu_project_gantt",
                "project.menu_project_task",
                "project.menu_project_project", "project.menu_project_service", "project.menu_project_resource",
                "project.menu_project_assignment"))
            notNull(XmlIds.find(env, xmlid), "missing project xmlid: " + xmlid);

        Map<String, String> models = new LinkedHashMap<>();
        models.put("project.project", "list,form,search");
        models.put("project.task", "gantt,kanban,list,form,search");
        models.put("project.service", "list,form,search");
        models.put("project.resource", "list,form,search");
        models.put("project.assignment", "list,form,search");
        for (Map.Entry<String, String> entry : models.entrySet()) {
            Map<String, Object> body = loadViews(app, entry.getKey(), entry.getValue());
            @SuppressWarnings("unchecked")
            Map<String, Object> views = (Map<String, Object>) body.get("views");
            String form = String.valueOf(((Map<?, ?>) views.get("form")).get("arch"));
            isTrue(form.contains("type=\"object\""), entry.getKey() + " form must expose object buttons");
        }

        for (String model : List.of("project.service", "project.resource", "project.assignment")) {
            WebApp.Response load = app.handle("GET", "/web/action/load",
                    "xmlid=project.action_project_" + model.substring("project.".length()));
            eq(model + " action load", load.status(), 200);
            Map<String, Object> descriptor = Json.object(load.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), model);
            notNull(descriptor.get("type"));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(env).get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String xmlid : List.of(
                "project.menu_project", "project.menu_project_board", "project.menu_project_gantt",
                "project.menu_project_task",
                "project.menu_project_project", "project.menu_project_service",
                "project.menu_project_resource", "project.menu_project_assignment"))
            isTrue(byXmlid.containsKey(xmlid), "missing menu: " + xmlid);
        eq(byXmlid.get("project.menu_project").get("name"), "Project Management");
        eq(byXmlid.get("project.menu_project").get("web_icon"), "lucide:briefcase");
        eq(byXmlid.get("project.menu_project_service").get("action_model"), "ir.actions.act_window");

        WebApp.Response bootstrap = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootstrap.status(), 200);
        List<?> assets = (List<?>) Json.object(bootstrap.body()).get("assets");
        for (String path : List.of(
                "/web/addons/project/static/src/css/project_board.css",
                "/web/addons/project/static/src/js/project_board.js",
                "/web/addons/project/static/src/js/project_gantt.js",
                "/web/addons/project/static/src/css/project_gantt.css"))
            isTrue(assets.stream().anyMatch(a -> path.equals(((Map<?, ?>) a).get("path"))),
                    "bootstrap must advertise " + path);
        isTrue(app.handle("GET", "/web/addons/project/static/src/js/project_gantt.js", null)
                .body().contains("project_gantt"));
        isTrue(app.handle("GET", "/web/addons/project/static/src/xml/project_gantt.xml", null)
                .body().contains("project.GanttSummary"));
        WebApp.Response js = app.handle("GET",
                "/web/addons/project/static/src/js/project_board.js", null);
        eq(js.status(), 200);
        isTrue(js.body().contains("service_id"));
        eq(app.handle("GET", "/web/addons/project/tests/js/project.test.js", null).status(), 404);

        eq(env.searchCount("project.task", Query.of()), 0);
        isTrue(rt.modules.installDemo("project") > 0);
        for (String model : List.of("project.project", "project.task", "project.service",
                "project.resource", "project.assignment"))
            isTrue(env.searchCount(model, Query.of()) > 0, "demo rows missing for " + model);
        notNull(XmlIds.find(env, "project.demo_project_launch"));
        notNull(XmlIds.find(env, "project.demo_assignment_lead"));

        rt.modules.uninstall("project");
        eq(rt.modules.info("project").state(), ModuleState.UNINSTALLED);
        Env after = new Env(rt.manager.current(), rt.memory);
        for (String model : List.of("project.project", "project.task", "project.service",
                "project.resource", "project.assignment"))
            isNull(rt.manager.current().model(model));
        for (String xmlid : List.of("project.view_service_form", "project.action_project_assignment",
                "project.menu_project_service", "project.menu_project_resource"))
            isNull(XmlIds.find(after, xmlid));
        eq(app.handle("GET", "/web/addons/project/static/src/js/project_board.js", null).status(), 404);
    }

    @Test("Given project, service, resource and task records in the project addon runtime; when I assign a resource, confirm and complete the allocation, log time and transition the project; then allocations fill links and task hours, quotes and workload summaries reflect rates and hours, project summaries expose totals and reject completion with open tasks")
    public void projectLifecycleServiceCostAndAllocations() throws Exception {
        Runtime rt = installProject();
        Env env = rt.installed;
        int service = intOf(env.invoke("project.service", List.of(), "create",
                Map.of("name", "  Implementation  ", "code", "  IMPL  ", "rate", 150.0)));
        int otherService = intOf(env.invoke("project.service", List.of(), "create",
                Map.of("name", "Support", "code", "SUP", "rate", 90.0)));
        int resource = intOf(env.invoke("project.resource", List.of(), "create",
                Map.of("name", "  Lead Consultant  ", "capacity", 8.0, "cost_rate", 80.0)));
        int archived = intOf(env.invoke("project.resource", List.of(), "create",
                Map.of("name", "Archived", "capacity", 4.0, "active", false)));
        int secondResource = intOf(env.invoke("project.resource", List.of(), "create",
                Map.of("name", "Reviewer", "capacity", 6.0, "cost_rate", 60.0)));
        eq(env.read("project.service", service, "name"), "Implementation");
        eq(env.read("project.service", service, "code"), "IMPL");
        eq(env.read("project.resource", resource, "name"), "Lead Consultant");

        int project = env.create("project.project", Map.of("name", "Launch",
                "budget", 10000.0));
        int task = env.create("project.task", Map.of("name", "Deliver", "project_id", project,
                "service_id", service, "planned_hours", 10.0));

        eq(env.invoke("project.project", List.of(project), "action_start"), Boolean.TRUE);
        eq(env.read("project.project", project, "state"), "in_progress");

        Object assigned = env.invoke("project.task", List.of(task), "action_assign_resource",
                resource, 6);
        isTrue(assigned instanceof List<?> list && list.size() == 1,
                "assign must return created allocation ids");
        int assignment = intOf(((List<?>) assigned).get(0));
        eq(env.read("project.assignment", assignment, "state"), "planned");
        eq(env.read("project.assignment", assignment, "name"), "Deliver - Lead Consultant");
        eq(relation(env, "project.assignment", assignment, "project_id"), project);
        eq(relation(env, "project.assignment", assignment, "service_id"), service);
        eq(relation(env, "project.assignment", assignment, "resource_id"), resource);
        assertNumEq(env.read("project.assignment", assignment, "hours"), 6.0);

        eq(env.invoke("project.assignment", List.of(assignment), "action_confirm"), Boolean.TRUE);
        eq(env.read("project.assignment", assignment, "state"), "confirmed");
        eq(env.invoke("project.assignment", List.of(assignment), "action_done"), Boolean.TRUE);
        eq(env.read("project.assignment", assignment, "state"), "done");
        assertNumEq(env.read("project.task", task, "effective_hours"), 6.0);

        Object logged = env.invoke("project.task", List.of(task), "action_log_time", 2.5);
        assertNumEq(logged, 8.5);
        assertNumEq(env.read("project.task", task, "effective_hours"), 8.5);

        Map<String, Object> summary = resultOrMap(env.invoke("project.project", List.of(project),
                "project_summary"));
        assertNumEq(summary.get("planned_hours"), 10.0);
        assertNumEq(summary.get("effective_hours"), 8.5);
        assertNumEq(summary.get("allocated_hours"), 6.0);
        List<?> taskGroups = (List<?>) summary.get("tasks_by_state");
        eq(taskGroups.size(), 1);
        eq(((Map<?, ?>) taskGroups.get(0)).get("state"), "todo");
        eq(intOf(((Map<?, ?>) taskGroups.get(0)).get("__count")), 1);
        List<?> assignmentGroups = (List<?>) summary.get("assignments_by_state");
        eq(((Map<?, ?>) assignmentGroups.get(0)).get("state"), "done");

        Throwable open = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.project", List.of(project), "action_complete"));
        isTrue(String.valueOf(open.getMessage()).contains("open tasks"), open.getMessage());
        eq(env.invoke("project.task", List.of(task), "action_done"), Boolean.TRUE);
        eq(env.invoke("project.project", List.of(project), "action_complete"), Boolean.TRUE);
        eq(env.read("project.project", project, "state"), "done");
        Throwable restart = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.project", List.of(project), "action_start"));
        isTrue(String.valueOf(restart.getMessage()).contains("completed project"),
                restart.getMessage());

        Map<String, Object> workload = resultOrMap(env.invoke("project.resource", List.of(resource),
                "workload_summary"));
        assertNumEq(workload.get("total_hours"), 0.0);
        eq(intOf(workload.get("assignment_count")), 0);

        int followUp = env.create("project.task", Map.of("name", "Follow up",
                "project_id", project, "service_id", service));
        List<?> extra = (List<?>) env.invoke("project.task", List.of(followUp),
                "action_assign_resource", resource, 4);
        int second = intOf(extra.get(0));
        Map<String, Object> resourceLoad = resultOrMap(env.invoke("project.resource",
                List.of(resource), "workload_summary"));
        assertNumEq(resourceLoad.get("total_hours"), 4.0);
        eq(intOf(resourceLoad.get("assignment_count")), 1);
        Map<?, ?> resourceEntry = (Map<?, ?>) ((List<?>) resourceLoad.get("resources")).get(0);
        assertNumEq(resourceEntry.get("capacity"), 8.0);
        eq(relation(env, "project.assignment", second, "resource_id"), resource);
        eq(env.invoke("project.assignment", List.of(second), "action_reassign", secondResource),
                Boolean.TRUE);
        eq(relation(env, "project.assignment", second, "resource_id"), secondResource);
        Map<String, Object> moved = resultOrMap(env.invoke("project.resource",
                List.of(secondResource), "workload_summary"));
        assertNumEq(moved.get("total_hours"), 4.0);
        eq(env.invoke("project.assignment", List.of(second), "action_cancel"), Boolean.TRUE);
        Map<String, Object> cancelledLoad = resultOrMap(env.invoke("project.resource",
                List.of(secondResource), "workload_summary"));
        assertNumEq(cancelledLoad.get("total_hours"), 0.0);
        eq(env.invoke("project.assignment", List.of(second), "action_reset"), Boolean.TRUE);
        eq(env.read("project.assignment", second, "state"), "planned");

        Throwable doneCancel = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(assignment), "action_cancel"));
        isTrue(String.valueOf(doneCancel.getMessage()).contains("done assignment"),
                doneCancel.getMessage());
        Throwable doneReset = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(assignment), "action_reset"));
        isTrue(String.valueOf(doneReset.getMessage()).contains("done assignment"),
                doneReset.getMessage());
        Throwable closedReassign = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(assignment), "action_reassign",
                        secondResource));
        isTrue(String.valueOf(closedReassign.getMessage()).contains("only open assignments"),
                closedReassign.getMessage());

        Object cost = env.invoke("project.service", List.of(service), "calculate_cost", 2.5);
        assertNumEq(cost, 375.0);
        Throwable badHours = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.service", List.of(service), "calculate_cost", 0));
        isTrue(String.valueOf(badHours.getMessage()).contains("hours"), badHours.getMessage());
        eq(env.invoke("project.service", List.of(service), "action_archive"), Boolean.TRUE);
        eq(env.read("project.service", service, "active"), false);
        eq(env.invoke("project.service", List.of(service), "action_restore"), Boolean.TRUE);
        eq(env.read("project.service", service, "active"), true);

        Throwable archivedAssign = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.task", List.of(followUp), "action_assign_resource",
                        archived, 1));
        isTrue(String.valueOf(archivedAssign.getMessage()).contains("archived resource"),
                archivedAssign.getMessage());
        int cancelledTask = env.create("project.task", Map.of("name", "Cancelled task",
                "state", "cancelled"));
        Throwable cancelledAssign = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.task", List.of(cancelledTask), "action_assign_resource",
                        resource, 1));
        isTrue(String.valueOf(cancelledAssign.getMessage()).contains("cancelled task"),
                cancelledAssign.getMessage());
        Throwable mismatch = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(), "create",
                        Map.of("task_id", followUp, "resource_id", resource,
                                "service_id", otherService)));
        isTrue(String.valueOf(mismatch.getMessage()).contains("service must match task service"),
                mismatch.getMessage());
        Throwable zeroHours = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(), "create",
                        Map.of("task_id", followUp, "resource_id", resource, "hours", 0)));
        isTrue(String.valueOf(zeroHours.getMessage()).contains("hours"), zeroHours.getMessage());
        Throwable badDates = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("project.assignment", List.of(), "create",
                        Map.of("task_id", followUp, "resource_id", resource,
                                "date_start", "2026-02-01", "date_end", "2026-01-01")));
        isTrue(String.valueOf(badDates.getMessage()).contains("date_end"), badDates.getMessage());
    }

    @Test("Given a project management runtime with ACL enabled and project management records; when I call project, resource, service and allocation endpoints with valid and invalid callers; then authenticated mutations update state and reject missing uid or archived resources, public summaries return results, ACL denials return 403, and uninstall withdraws the routes")
    public void endpointsAndAccessRules() throws Exception {
        Runtime rt = installProject();
        Env env = rt.installed;
        eq(rt.router.routes().size(), 27);

        int service = env.create("project.service", Map.of("name", "Implementation",
                "code", "IMPL", "rate", 100.0));
        int resource = env.create("project.resource", Map.of("name", "Lead",
                "capacity", 8.0, "cost_rate", 80.0));
        int archived = env.create("project.resource", Map.of("name", "Archived",
                "capacity", 4.0, "active", false));
        int project = env.create("project.project", Map.of("name", "Launch"));
        int task = env.create("project.task", Map.of("name", "Deliver", "project_id", project,
                "service_id", service, "planned_hours", 4.0));

        AddonRouter.Result assigned = rt.router.dispatch("POST",
                "/project/task/" + task + "/assign", "uid=1",
                "{\"resource_id\":" + resource + ",\"hours\":4}");
        eq(assigned.status(), 200);
        Object assignedRaw = Json.object(assigned.body()).get("result");
        isTrue(assignedRaw instanceof List<?> list && list.size() == 1,
                "assign route must return created allocation id");
        int assignment = intOf(((List<?>) assignedRaw).get(0));

        eq(rt.router.dispatch("POST", "/project/assignment/" + assignment + "/confirm",
                "uid=1", null).status(), 200);
        eq(env.read("project.assignment", assignment, "state"), "confirmed");
        eq(rt.router.dispatch("POST", "/project/assignment/" + assignment + "/done",
                "uid=1", null).status(), 200);
        eq(env.read("project.assignment", assignment, "state"), "done");
        assertNumEq(env.read("project.task", task, "effective_hours"), 4.0);

        AddonRouter.Result logged = rt.router.dispatch("POST",
                "/project/task/" + task + "/log_time", "uid=1", "{\"hours\":1.5}");
        eq(logged.status(), 200);
        assertNumEq(Json.object(logged.body()).get("result"), 5.5);
        assertNumEq(env.read("project.task", task, "effective_hours"), 5.5);

        AddonRouter.Result secondAssign = rt.router.dispatch("POST",
                "/project/task/" + task + "/assign", "uid=1",
                "{\"resource_id\":" + resource + ",\"hours\":2}");
        eq(secondAssign.status(), 200);
        int secondAssignment = intOf(((List<?>) Json.object(secondAssign.body())
                .get("result")).get(0));

        AddonRouter.Result projectSummary = rt.router.dispatch("GET",
                "/project/project/" + project + "/summary", null, null);
        eq(projectSummary.status(), 200);
        Map<String, Object> summary = resultOf(projectSummary);
        assertNumEq(summary.get("planned_hours"), 4.0);
        assertNumEq(summary.get("effective_hours"), 5.5);
        assertNumEq(summary.get("allocated_hours"), 6.0);

        AddonRouter.Result workload = rt.router.dispatch("GET",
                "/project/resource/" + resource + "/workload", null, null);
        eq(workload.status(), 200);
        Map<String, Object> load = resultOf(workload);
        assertNumEq(load.get("total_hours"), 2.0);
        eq(intOf(load.get("assignment_count")), 1);

        AddonRouter.Result quote = rt.router.dispatch("GET",
                "/project/service/" + service + "/quote", "hours=2.5", null);
        eq(quote.status(), 200);
        assertNumEq(Json.object(quote.body()).get("result"), 250.0);

        eq(rt.router.dispatch("POST", "/project/project/" + project + "/start",
                "uid=1", null).status(), 200);
        eq(env.read("project.project", project, "state"), "in_progress");
        AddonRouter.Result complete = rt.router.dispatch("POST",
                "/project/project/" + project + "/complete", "uid=1", null);
        eq(complete.status(), 400);
        isTrue(String.valueOf(Json.object(complete.body()).get("error"))
                .contains("open tasks"), complete.body());

        AddonRouter.Result anonymous = rt.router.dispatch("POST",
                "/project/task/" + task + "/assign", null,
                "{\"resource_id\":" + resource + "}");
        eq(anonymous.status(), 400);
        isTrue(String.valueOf(Json.object(anonymous.body()).get("error"))
                .contains("authentication required"), anonymous.body());
        eq(rt.router.dispatch("GET", "/project/assignment/" + assignment + "/confirm",
                "uid=1", null).status(), 405);
        AddonRouter.Result missing = rt.router.dispatch("POST",
                "/project/task/" + task + "/assign", "uid=1", "{}");
        eq(missing.status(), 400);
        isTrue(String.valueOf(Json.object(missing.body()).get("error"))
                .contains("resource_id"), missing.body());
        AddonRouter.Result archivedAssign = rt.router.dispatch("POST",
                "/project/task/" + task + "/assign", "uid=1",
                "{\"resource_id\":" + archived + "}");
        eq(archivedAssign.status(), 400);
        isTrue(String.valueOf(Json.object(archivedAssign.body()).get("error"))
                .contains("archived resource"), archivedAssign.body());

        new MetaAdmin(rt.manager, rt.memory, EnvRecordOps.factory(rt.manager, rt.memory))
                .metaModel().sync();
        int modelId = modelId(env, "project.assignment");
        Map<String, Object> readOnly = new LinkedHashMap<>();
        readOnly.put("name", "assignment read only");
        readOnly.put("model_id", modelId);
        readOnly.put("active", true);
        readOnly.put("perm_read", true);
        int accessId = env.create(AclDefs.IR_MODEL_ACCESS, readOnly);
        AddonRouter.Result denied = rt.router.dispatch("POST",
                "/project/assignment/" + secondAssignment + "/confirm", "uid=2", null);
        eq(denied.status(), 403);
        isTrue(String.valueOf(Json.object(denied.body()).get("error")).contains("write"),
                denied.body());
        env.write(AclDefs.IR_MODEL_ACCESS, List.of(accessId), Map.of("perm_write", true));
        AddonRouter.Result allowed = rt.router.dispatch("POST",
                "/project/assignment/" + secondAssignment + "/confirm", "uid=2", null);
        eq(allowed.status(), 200);
        eq(env.read("project.assignment", secondAssignment, "state"), "confirmed");

        rt.modules.uninstall("project");
        eq(rt.modules.info("project").state(), ModuleState.UNINSTALLED);
        isTrue(rt.router.routes().isEmpty());
        isNull(rt.router.dispatch("GET", "/project/ping", null, null));
    }

    @Test("Given the project addon adopts the auto-installed built-in resource addon; when a service resource adopts a working calendar and an allocation is planned for it; then working intervals, worked hours, worked days, next working moment and duration scheduling are delegated to ResourceCalendarService; And the allocation planned end uses the assigned resource calendar without duplicating scheduling rules; And a resource without a working calendar fails closed")
    public void projectResourceAdoptsResourceCalendar() throws Exception {
        isTrue(AddonPackage.manifest("resource").autoInstall);
        isTrue("resource.calendar".equals(ProjectDefs.defs().stream()
                .filter(d -> "project.resource".equals(d.name))
                .findFirst().orElseThrow().fields.stream()
                .filter(f -> "calendar_id".equals(f.name))
                .findFirst().orElseThrow().comodel));
        Runtime rt = installProject();
        Env env = rt.installed;
        Map<String, Object> calVals = new LinkedHashMap<>();
        calVals.put("name", "Project Team Calendar");
        calVals.put("tz", "UTC");
        int cal = env.create("resource.calendar", calVals);
        for (int d = 0; d <= 4; d++) {
            Map<String, Object> attendance = new LinkedHashMap<>();
            attendance.put("calendar_id", cal);
            attendance.put("name", "Weekday");
            attendance.put("dayofweek", String.valueOf(d));
            attendance.put("hour_from", 9.0);
            attendance.put("hour_to", 17.0);
            env.create("resource.calendar.attendance", attendance);
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("name", "Canonical Developer");
        canonical.put("calendar_id", cal);
        int canonicalId = env.create("resource.resource", canonical);

        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Developer");
        vals.put("calendar_id", cal);
        vals.put("resource_id", canonicalId);
        int resource = env.create("project.resource", vals);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> intervals = (List<Map<String, Object>>) env.invoke(
                "project.resource", List.of(resource), "get_working_intervals",
                "2026-01-05T00:00:00", "2026-01-10T00:00:00");
        eq(5, intervals.size());
        eq("2026-01-05T09:00:00", intervals.get(0).get("date_from"));
        eq("2026-01-05T17:00:00", intervals.get(0).get("date_to"));
        assertNumEq(env.invoke("project.resource", List.of(resource), "worked_hours",
                "2026-01-05T00:00:00", "2026-01-10T00:00:00"), 40.0);
        eq(env.invoke("project.resource", List.of(resource), "worked_days",
                "2026-01-05T00:00:00", "2026-01-10T00:00:00"), 5);
        eq(env.invoke("project.resource", List.of(resource), "next_working_moment",
                "2026-01-05T00:00:00"), "2026-01-05T09:00:00");
        eq(env.invoke("project.resource", List.of(resource), "schedule_end",
                "2026-01-05T09:00:00", 480L), "2026-01-05T17:00:00");

        int task = env.create("project.task", Map.of("name", "Calendar integration"));
        Map<String, Object> assignmentVals = new LinkedHashMap<>();
        assignmentVals.put("name", "Developer allocation");
        assignmentVals.put("task_id", task);
        assignmentVals.put("resource_id", resource);
        assignmentVals.put("hours", 8.0);
        assignmentVals.put("date_start", "2026-01-05");
        int assignment = env.create("project.assignment", assignmentVals);
        eq(env.invoke("project.assignment", List.of(assignment), "planned_end"),
                "2026-01-05T17:00:00");

        int plain = env.create("project.resource", Map.of("name", "Unscheduled"));
        throwsOf(IllegalArgumentException.class, () -> env.invoke("project.resource",
                List.of(plain), "get_working_intervals",
                "2026-01-05T00:00:00", "2026-01-10T00:00:00"));
    }

    @Test("Given decimal service rates and fractional task hours; when I calculate cost and summarize a project; then accumulation and rounding use exact decimal HALF_UP")
    public void exactDecimalCostAndSummary() throws Exception {
        Runtime rt = installProject();
        Env env = rt.installed;
        int service = intOf(env.invoke("project.service", List.of(), "create",
                Map.of("name", "Precision", "code", "PREC", "rate", 1.005)));
        assertNumEq(env.invoke("project.service", List.of(service), "calculate_cost", 1.0), 1.01);
        int project = env.create("project.project", Map.of("name", "Exact", "budget", 100.0));
        env.create("project.task", Map.of("name", "First", "project_id", project, "planned_hours", 0.1));
        env.create("project.task", Map.of("name", "Second", "project_id", project, "planned_hours", 0.2));
        Map<String, Object> summary = resultOrMap(env.invoke("project.project",
                List.of(project), "project_summary"));
        assertNumEq(summary.get("planned_hours"), 0.3);
    }

    private static Map<String, Object> resultOrMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) throw new AssertionError("expected map: " + raw);
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) map;
        return out;
    }

    private static void assertNumEq(Object actual, double expected) {
        isTrue(actual instanceof Number, "expected number but got " + actual);
        eq(((Number) actual).doubleValue(), expected);
    }
}
