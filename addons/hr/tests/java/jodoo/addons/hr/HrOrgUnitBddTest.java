package jodoo.addons.hr;

import jodoo.addons.hr.models.HrDefs;
import jodoo.addons.hr.models.HrModels;
import jodoo.addons.hr.models.HrOrgService;
import jodoo.core.bdd.BddSupport;
import jodoo.core.expr.Values;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.res.ResourceCalendarDefs;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/hr/tests/features/hr_org_units.feature. */
public class HrOrgUnitBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;
    private int companyId;
    private int groupId;

    @Before
    public void setup() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(HrDefs.defs());
        defs.addAll(ResourceCalendarDefs.defs());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        companyId = BddSupport.resCompany(env, "Alpha", currency);
        groupId = BddSupport.resGroup(env, "Internal User", null);
        // uid 1 is Odoo's SUPERUSER_ID; reserve it before creating test users.
        BddSupport.resUser(env, "admin", "Admin", companyId, List.of(groupId));
    }

    private int user(String login) throws Exception {
        return BddSupport.resUser(env, login, login, companyId, List.of(groupId));
    }

    private int unit(String name, String code, int parentId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("code", code);
        if (parentId > 0) vals.put("parent_id", parentId);
        return HrOrgService.createUnit(env, vals);
    }

    private int intOf(Object value) { return ((Number) value).intValue(); }

    private static String today() { return LocalDate.now().toString(); }

    @Test("Given the hr addon package is registered; when ModuleManager installs it and then uninstalls it; then org unit, employee and assignment models and their methods are live while installed and the package declares three access rows and owned rows are removed on uninstall")
    public void addonInstallsAndWithdrawsModels() throws Exception {
        isTrue(AddonPackage.discover().contains("hr"));
        eq(AddonPackage.code("hr").get(0).modelClasses(), HrModels.classes());
        eq(AddonPackage.accessCsv("hr").size(), 3);

        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        isTrue(manager.current().model(HrDefs.ORG_UNIT) == null);
        long before = manager.generation();
        modules.install("hr");
        isTrue(manager.generation() > before, "install must publish a new generation");
        for (String model : List.of(HrDefs.ORG_UNIT, HrDefs.EMPLOYEE, HrDefs.ASSIGNMENT))
            notNull(manager.current().model(model));
        for (String method : List.of("action_archive", "action_activate", "action_reparent"))
            isTrue(manager.current().defs().stream()
                    .filter(d -> HrDefs.ORG_UNIT.equals(d.target()))
                    .anyMatch(d -> d.methods.containsKey(method)), "missing unit method " + method);
        for (String method : List.of("action_transfer", "action_archive"))
            isTrue(manager.current().defs().stream()
                    .filter(d -> HrDefs.EMPLOYEE.equals(d.target()))
                    .anyMatch(d -> d.methods.containsKey(method)), "missing employee method " + method);
        isTrue(manager.current().defs().stream()
                .filter(d -> HrDefs.ASSIGNMENT.equals(d.target()))
                .anyMatch(d -> d.methods.containsKey("action_end")), "missing assignment end method");

        Env installed = new Env(manager.current(), memory);
        int unitId = installed.create(HrDefs.ORG_UNIT,
                Map.of("name", "Installed", "code", "INST"));
        isTrue(Values.bool(installed.read(HrDefs.ORG_UNIT, unitId, "active")));
        modules.uninstall("hr");
        isTrue(manager.current().model(HrDefs.ORG_UNIT) == null);
        isTrue(memory.get(HrDefs.ORG_UNIT, unitId) == null, "owned rows must be removed on uninstall");
    }

    @Test("Given a fresh HR runtime; when an administrator creates a hierarchy of organization units through the HR service; then the parent links and root-to-unit paths are stored and duplicate codes, blank names or codes and unknown or inactive parents are rejected")
    public void creatingUnitsValidatesHierarchy() throws Exception {
        int hq = unit("Head Office", "HQ", 0);
        int deptA = unit("Dept A", "DEPT-A", hq);
        int teamA1 = unit("Team A1", "TEAM-A1", deptA);
        eq(intOf(env.read(HrDefs.ORG_UNIT, deptA, "parent_id")), hq);
        eq(intOf(env.read(HrDefs.ORG_UNIT, teamA1, "parent_id")), deptA);
        eq(Values.idsOf(env.read(HrDefs.ORG_UNIT, hq, "child_ids")), List.of(deptA));
        eq(Values.idsOf(env.read(HrDefs.ORG_UNIT, deptA, "child_ids")), List.of(teamA1));
        eq(HrOrgService.unitPath(env, teamA1), List.of("Head Office", "Dept A", "Team A1"));
        eq(HrOrgService.unitPath(env, hq), List.of("Head Office"));

        throwsOf(IllegalArgumentException.class,
                () -> unit("Duplicate", "DEPT-A", 0));
        throwsOf(IllegalArgumentException.class,
                () -> unit("Orphan", "ORPH", 999999));
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.createUnit(env, Map.of("name", "No code", "code", "   ")));
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.createUnit(env, Map.of("name", "   ", "code", "X")));

        int temp = unit("Temp", "TEMP", hq);
        HrOrgService.archiveUnit(env, temp);
        throwsOf(IllegalStateException.class,
                () -> unit("Child of Temp", "CHILD-TEMP", temp));
        eq(env.read(HrDefs.ORG_UNIT, temp, "code"), "TEMP");
        isFalse(Values.bool(env.read(HrDefs.ORG_UNIT, temp, "active")));
    }

    @Test("Given an organization tree with sibling departments; when a unit is reparented under itself, its descendant or a valid sibling and then archived units participate; then cycle moves and archived participants are rejected and valid subtree moves update paths")
    public void reparentingRejectsCyclesAndArchivedUnits() throws Exception {
        int hq = unit("Head Office", "HQ", 0);
        int deptA = unit("Dept A", "DEPT-A", hq);
        int teamA1 = unit("Team A1", "TEAM-A1", deptA);
        int deptB = unit("Dept B", "DEPT-B", hq);

        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.reparent(env, deptA, deptA));
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.reparent(env, deptA, teamA1));
        eq(intOf(env.read(HrDefs.ORG_UNIT, deptA, "parent_id")), hq);

        HrOrgService.reparent(env, deptA, deptB);
        eq(intOf(env.read(HrDefs.ORG_UNIT, deptA, "parent_id")), deptB);
        eq(HrOrgService.unitPath(env, teamA1),
                List.of("Head Office", "Dept B", "Dept A", "Team A1"));
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.reparent(env, deptA, 999999));

        int archived = unit("Old", "OLD", hq);
        HrOrgService.archiveUnit(env, archived);
        int live = unit("Live", "LIVE", hq);
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.reparent(env, live, archived));
        HrOrgService.archiveUnit(env, live);
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.reparent(env, live, deptB));
    }

    @Test("Given units with active child units and an active employee; when the organization tries to archive units and activate children of archived parents; then units with active children or active employees cannot be archived, activation requires an active parent, and archived employees release the guard")
    public void archivingGuardsChildrenAndEmployees() throws Exception {
        int hq = unit("Head Office", "HQ", 0);
        int deptA = unit("Dept A", "DEPT-A", hq);
        int teamA1 = unit("Team A1", "TEAM-A1", deptA);
        int alice = user("alice");
        int employee = HrOrgService.hire(env, Map.of("name", "Alice",
                "employee_no", "E001", "user_id", alice), deptA, "member", "joined");

        throwsOf(IllegalStateException.class, () -> HrOrgService.archiveUnit(env, deptA));
        HrOrgService.archiveUnit(env, teamA1);
        throwsOf(IllegalStateException.class, () -> HrOrgService.archiveUnit(env, deptA));
        HrOrgService.archiveEmployee(env, employee);
        HrOrgService.archiveUnit(env, deptA);
        isFalse(Values.bool(env.read(HrDefs.ORG_UNIT, deptA, "active")));

        HrOrgService.archiveUnit(env, hq);
        throwsOf(IllegalStateException.class, () -> HrOrgService.activateUnit(env, deptA));
        HrOrgService.activateUnit(env, hq);
        HrOrgService.activateUnit(env, deptA);
        isTrue(Values.bool(env.read(HrDefs.ORG_UNIT, deptA, "active")));
    }

    @Test("Given a company with active users and an organization tree; when employees are hired into units and a manager is appointed; then each hire gets an active assignment and headcount aggregates descendants, while duplicate employee numbers, reused users, inactive units and out-of-subtree managers are rejected")
    public void hiringAssignsEmployeesAndCountsDescendants() throws Exception {
        int hq = unit("Head Office", "HQ", 0);
        int deptA = unit("Dept A", "DEPT-A", hq);
        int teamA1 = unit("Team A1", "TEAM-A1", deptA);
        int deptB = unit("Dept B", "DEPT-B", hq);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");

        int aliceEmp = HrOrgService.hire(env, Map.of("name", "Alice",
                "employee_no", "E001", "user_id", alice, "job_title", "Lead"),
                deptA, "manager", "onboard");
        int bobEmp = HrOrgService.hire(env, Map.of("name", "Bob",
                "employee_no", "E002", "user_id", bob),
                teamA1, "member", "onboard");
        eq(HrOrgService.headcount(env, deptA), 2);
        eq(HrOrgService.headcount(env, teamA1), 1);
        eq(HrOrgService.headcount(env, deptB), 0);
        eq(intOf(env.read(HrDefs.EMPLOYEE, aliceEmp, "unit_id")), deptA);
        isTrue(Values.bool(env.read(HrDefs.EMPLOYEE, aliceEmp, "active")));

        int aliceAssignment = HrOrgService.activeAssignmentId(env, aliceEmp);
        isTrue(aliceAssignment > 0);
        eq(env.read(HrDefs.ASSIGNMENT, aliceAssignment, "state"), "active");
        eq(intOf(env.read(HrDefs.ASSIGNMENT, aliceAssignment, "unit_id")), deptA);
        eq(env.read(HrDefs.ASSIGNMENT, aliceAssignment, "role"), "manager");
        eq(env.read(HrDefs.ASSIGNMENT, aliceAssignment, "started_on"), today());
        eq(env.read(HrDefs.ASSIGNMENT, aliceAssignment, "reason"), "onboard");

        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.hire(env, Map.of("name", "Dup",
                        "employee_no", "E001"), deptA, "member", "dup"));
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.hire(env, Map.of("name", "Reuse",
                        "employee_no", "E003", "user_id", alice), deptA, "member", "dup"));
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.hire(env, Map.of("name", "Ghost",
                        "employee_no", "E004"), 999999, "member", "ghost"));
        int temp = unit("Temp", "TEMP", hq);
        HrOrgService.archiveUnit(env, temp);
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.hire(env, Map.of("name", "Late",
                        "employee_no", "E005", "user_id", carol), temp, "member", "late"));

        HrOrgService.setUnitManager(env, deptA, bobEmp);
        eq(intOf(env.read(HrDefs.ORG_UNIT, deptA, "manager_id")), bobEmp);
        HrOrgService.setUnitManager(env, deptA, aliceEmp);
        eq(intOf(env.read(HrDefs.ORG_UNIT, deptA, "manager_id")), aliceEmp);
        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.setUnitManager(env, deptB, bobEmp));
    }

    @Test("Given an employee assigned to a unit; when the employee is transferred, transferred again, end-assigned and queried for history; then each transfer ends the previous assignment and creates a new active one with role inheritance, ending the last assignment leaves no active assignment or unit, and repeated end or same-unit or archived-unit transfers are rejected")
    public void transfersAndEndingAssignmentsKeepHistory() throws Exception {
        int hq = unit("Head Office", "HQ", 0);
        int deptA = unit("Dept A", "DEPT-A", hq);
        int teamA1 = unit("Team A1", "TEAM-A1", deptA);
        int deptB = unit("Dept B", "DEPT-B", hq);
        int alice = user("alice");
        int employee = HrOrgService.hire(env, Map.of("name", "Alice",
                "employee_no", "E001", "user_id", alice), deptA, "member", "start");
        int first = HrOrgService.activeAssignmentId(env, employee);

        throwsOf(IllegalArgumentException.class,
                () -> HrOrgService.transfer(env, employee, deptA, null, "same"));
        int archived = unit("Old", "OLD", hq);
        HrOrgService.archiveUnit(env, archived);
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.transfer(env, employee, archived, null, "closed"));

        int second = HrOrgService.transfer(env, employee, teamA1, "manager", "promotion");
        isFalse(second == first);
        eq(env.read(HrDefs.ASSIGNMENT, first, "state"), "ended");
        eq(env.read(HrDefs.ASSIGNMENT, first, "ended_on"), today());
        eq(env.read(HrDefs.ASSIGNMENT, first, "reason"), "promotion");
        eq(env.read(HrDefs.ASSIGNMENT, second, "state"), "active");
        eq(intOf(env.read(HrDefs.ASSIGNMENT, second, "unit_id")), teamA1);
        eq(env.read(HrDefs.ASSIGNMENT, second, "role"), "manager");
        eq(env.read(HrDefs.ASSIGNMENT, second, "started_on"), today());
        eq(intOf(env.read(HrDefs.EMPLOYEE, employee, "unit_id")), teamA1);
        eq(HrOrgService.headcount(env, deptA), 1);

        int third = HrOrgService.transfer(env, employee, deptB, null, "reorg");
        eq(env.read(HrDefs.ASSIGNMENT, second, "state"), "ended");
        eq(env.read(HrDefs.ASSIGNMENT, second, "reason"), "reorg");
        eq(env.read(HrDefs.ASSIGNMENT, third, "state"), "active");
        eq(env.read(HrDefs.ASSIGNMENT, third, "role"), "manager");
        eq(intOf(env.read(HrDefs.ASSIGNMENT, third, "unit_id")), deptB);
        eq(HrOrgService.activeAssignmentId(env, employee), third);

        List<Integer> history = new ArrayList<>(env.search(HrDefs.ASSIGNMENT,
                Query.of().domain(List.of(List.of("employee_id", "=", employee)))));
        history.sort(Integer::compareTo);
        eq(history, List.of(first, second, third));

        HrOrgService.endAssignment(env, third, "left role");
        eq(env.read(HrDefs.ASSIGNMENT, third, "state"), "ended");
        eq(env.read(HrDefs.ASSIGNMENT, third, "ended_on"), today());
        eq(env.read(HrDefs.ASSIGNMENT, third, "reason"), "left role");
        eq(HrOrgService.activeAssignmentId(env, employee), 0);
        isTrue(env.read(HrDefs.EMPLOYEE, employee, "unit_id") == null,
                "ending the active assignment must clear the current unit");
        eq(HrOrgService.headcount(env, deptB), 0);
        throwsOf(IllegalStateException.class,
                () -> HrOrgService.endAssignment(env, third, "again"));
    }

    @Test("Given the hr addon adopts the auto-installed built-in resource addon; when an employee adopts a working calendar and a resource-specific leave; then working intervals, worked hours and schedule end are delegated to ResourceCalendarService without duplicating rules; And an employee without a calendar fails closed")
    public void employeeAdoptsResourceCalendar() throws Exception {
        isTrue(AddonPackage.manifest("resource").autoInstall);
        isTrue("resource.calendar".equals(HrDefs.defs().stream()
                .filter(d -> HrDefs.EMPLOYEE.equals(d.name))
                .findFirst().orElseThrow().fields.stream()
                .filter(f -> "calendar_id".equals(f.name))
                .findFirst().orElseThrow().comodel));
        Map<String, Object> calVals = new LinkedHashMap<>();
        calVals.put("name", "Employee Calendar");
        calVals.put("tz", "UTC");
        int cal = env.create(ResourceCalendarDefs.CALENDAR, calVals);
        for (int d = 0; d <= 4; d++) {
            Map<String, Object> attendance = new LinkedHashMap<>();
            attendance.put("calendar_id", cal);
            attendance.put("name", "Weekday");
            attendance.put("dayofweek", String.valueOf(d));
            attendance.put("hour_from", 9.0);
            attendance.put("hour_to", 17.0);
            env.create(ResourceCalendarDefs.ATTENDANCE, attendance);
        }
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("name", "Employee Resource");
        canonical.put("calendar_id", cal);
        int canonicalId = env.create(ResourceCalendarDefs.RESOURCE, canonical);
        Map<String, Object> leave = new LinkedHashMap<>();
        leave.put("calendar_id", cal);
        leave.put("resource_id", canonicalId);
        leave.put("name", "Afternoon off");
        leave.put("date_from", "2026-01-05T12:00:00");
        leave.put("date_to", "2026-01-05T13:00:00");
        env.create(ResourceCalendarDefs.LEAVES, leave);

        Map<String, Object> employeeVals = new LinkedHashMap<>();
        employeeVals.put("name", "Alice");
        employeeVals.put("employee_no", "E-CAL-1");
        employeeVals.put("calendar_id", cal);
        employeeVals.put("resource_id", canonicalId);
        int employee = env.create(HrDefs.EMPLOYEE, employeeVals);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> intervals = (List<Map<String, Object>>) env.invoke(
                HrDefs.EMPLOYEE, List.of(employee), "get_working_intervals",
                "2026-01-05T00:00:00", "2026-01-06T00:00:00");
        eq(2, intervals.size());
        eq("2026-01-05T09:00:00", intervals.get(0).get("date_from"));
        eq("2026-01-05T12:00:00", intervals.get(0).get("date_to"));
        eq("2026-01-05T13:00:00", intervals.get(1).get("date_from"));
        eq("2026-01-05T17:00:00", intervals.get(1).get("date_to"));
        eq(env.invoke(HrDefs.EMPLOYEE, List.of(employee), "worked_hours",
                "2026-01-05T00:00:00", "2026-01-06T00:00:00"), 7.0);
        eq(env.invoke(HrDefs.EMPLOYEE, List.of(employee), "schedule_end",
                "2026-01-05T09:00:00", 480L), "2026-01-06T10:00:00");

        int plain = env.create(HrDefs.EMPLOYEE, Map.of("name", "Bob", "employee_no", "E-CAL-2"));
        throwsOf(IllegalArgumentException.class, () -> env.invoke(HrDefs.EMPLOYEE,
                List.of(plain), "get_working_intervals",
                "2026-01-05T00:00:00", "2026-01-06T00:00:00"));
    }
}
