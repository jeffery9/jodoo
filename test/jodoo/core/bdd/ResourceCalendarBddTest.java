package jodoo.core.bdd;

import jodoo.core.expr.Temporal;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResourceCalendarDefs;
import jodoo.core.res.ResourceCalendarService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/resource_calendar.feature. */
public class ResourceCalendarBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    @Before
    public void setup() {
        mgr = RegistryPresets.withResModels(List.of());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    private int calendar(String tz, boolean twoWeeks) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Calendar " + tz);
        vals.put("tz", tz);
        vals.put("two_weeks_calendar", twoWeeks);
        return env.create(ResourceCalendarDefs.CALENDAR, vals);
    }

    private int attendance(int calendarId, String dayofweek, double from, double to,
                           String weekType, String dateFrom, String dateTo) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("calendar_id", calendarId);
        vals.put("name", "Attendance");
        vals.put("hour_from", from);
        vals.put("hour_to", to);
        if (dayofweek != null) vals.put("dayofweek", dayofweek);
        if (weekType != null) vals.put("week_type", weekType);
        if (dateFrom != null) vals.put("date_from", dateFrom);
        if (dateTo != null) vals.put("date_to", dateTo);
        return env.create(ResourceCalendarDefs.ATTENDANCE, vals);
    }

    private int leave(Integer calendarId, Integer companyId, Integer resourceId,
                      String from, String to) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        if (calendarId != null) vals.put("calendar_id", calendarId);
        if (companyId != null) vals.put("company_id", companyId);
        if (resourceId != null) vals.put("resource_id", resourceId);
        vals.put("name", "Leave");
        vals.put("date_from", from);
        vals.put("date_to", to);
        return env.create(ResourceCalendarDefs.LEAVES, vals);
    }

    private static LocalDateTime utc(String text) { return LocalDateTime.parse(text); }

    private static String iso(ResourceCalendarService.Interval iv) {
        return iv.start() + "/" + iv.end();
    }

    @Test("Given a weekly calendar with Monday to Friday attendance from 09:00 to 17:00 UTC; when I query one full working week; then working intervals cover five 8-hour days in deterministic order; And worked hours are 40 and worked days are 5")
    public void weeklyWorkingHours() throws Exception {
        int cal = calendar("UTC", false);
        for (int d = 0; d <= 4; d++) attendance(cal, String.valueOf(d), 9, 17, null, null, null);
        LocalDateTime start = utc("2026-01-05T00:00:00");
        LocalDateTime end = utc("2026-01-10T00:00:00");
        List<ResourceCalendarService.Interval> intervals =
                ResourceCalendarService.workingIntervals(env, cal, start, end, null);
        eq(5, intervals.size());
        eq("2026-01-05T09:00/2026-01-05T17:00", iso(intervals.get(0)));
        eq("2026-01-09T09:00/2026-01-09T17:00", iso(intervals.get(4)));
        numEq(40.0, ResourceCalendarService.workedHours(env, cal, start, end, null));
        eq(5, ResourceCalendarService.workedDays(env, cal, start, end, null));
        numEq(env.invoke(ResourceCalendarDefs.CALENDAR, List.of(cal),
                "get_worked_hours", "2026-01-05T00:00:00", "2026-01-10T00:00:00"), 40.0);
    }

    @Test("Given a calendar in Asia/Tokyo with daily attendance from 23:00 to 01:00; when I query a single working day; then the UTC working interval starts on the previous day at 14:00 and ends at 16:00")
    public void timezoneBoundary() throws Exception {
        int cal = calendar("Asia/Tokyo", false);
        attendance(cal, "0", 23, 1, null, null, null);
        List<ResourceCalendarService.Interval> intervals = ResourceCalendarService.workingIntervals(
                env, cal, utc("2026-01-05T00:00:00"), utc("2026-01-06T00:00:00"), null);
        eq(1, intervals.size());
        eq("2026-01-05T14:00/2026-01-05T16:00", iso(intervals.get(0)));
        numEq(2.0, ResourceCalendarService.workedHours(env, cal,
                utc("2026-01-05T00:00:00"), utc("2026-01-06T00:00:00"), null));
    }

    @Test("Given a weekly calendar with a company holiday from 12:00 to 13:00; And a resource-specific leave from 15:00 to 16:00; when I query that working day for the resource; then the working interval is split into three intervals around the leaves; And another resource only sees the company holiday split")
    public void holidayAndResourceLeaveSplitting() throws Exception {
        int cal = calendar("UTC", false);
        attendance(cal, "0", 9, 17, null, null, null);
        int r1 = env.create(ResourceCalendarDefs.RESOURCE, Map.of("name", "Alice", "calendar_id", cal));
        int r2 = env.create(ResourceCalendarDefs.RESOURCE, Map.of("name", "Bob", "calendar_id", cal));
        leave(cal, null, null, "2026-01-05T12:00:00", "2026-01-05T13:00:00");
        leave(cal, null, r1, "2026-01-05T15:00:00", "2026-01-05T16:00:00");
        LocalDateTime start = utc("2026-01-05T00:00:00");
        LocalDateTime end = utc("2026-01-06T00:00:00");
        List<ResourceCalendarService.Interval> forR1 =
                ResourceCalendarService.workingIntervals(env, cal, start, end, r1);
        eq(3, forR1.size());
        eq("2026-01-05T09:00/2026-01-05T12:00", iso(forR1.get(0)));
        eq("2026-01-05T13:00/2026-01-05T15:00", iso(forR1.get(1)));
        eq("2026-01-05T16:00/2026-01-05T17:00", iso(forR1.get(2)));
        numEq(6.0, ResourceCalendarService.workedHours(env, cal, start, end, r1));
        List<ResourceCalendarService.Interval> forR2 =
                ResourceCalendarService.workingIntervals(env, cal, start, end, r2);
        eq(2, forR2.size());
        numEq(7.0, ResourceCalendarService.workedHours(env, cal, start, end, r2));
    }

    @Test("Given a weekly calendar from Monday to Friday 09:00 to 17:00; And a date-bounded Saturday attendance from 10:00 to 12:00; when I query that week; then worked hours are 42 and worked days are 6")
    public void dateBoundedAttendanceException() throws Exception {
        int cal = calendar("UTC", false);
        for (int d = 0; d <= 4; d++) attendance(cal, String.valueOf(d), 9, 17, null, null, null);
        attendance(cal, "5", 10, 12, null, "2026-01-10", "2026-01-10");
        LocalDateTime start = utc("2026-01-05T00:00:00");
        LocalDateTime end = utc("2026-01-11T00:00:00");
        numEq(42.0, ResourceCalendarService.workedHours(env, cal, start, end, null));
        eq(6, ResourceCalendarService.workedDays(env, cal, start, end, null));
    }

    @Test("Given a two-week calendar with week_type 0 on 09:00 to 12:00 and week_type 1 on 14:00 to 17:00; when I query two consecutive Mondays in different ISO week parities; then each Monday uses the attendance of its own week_type")
    public void twoWeeksCalendar() throws Exception {
        int cal = calendar("UTC", true);
        attendance(cal, "0", 9, 12, "0", null, null);
        attendance(cal, "0", 14, 17, "1", null, null);
        List<ResourceCalendarService.Interval> week2 = ResourceCalendarService.workingIntervals(
                env, cal, utc("2026-01-05T00:00:00"), utc("2026-01-06T00:00:00"), null);
        eq(1, week2.size());
        eq("2026-01-05T09:00/2026-01-05T12:00", iso(week2.get(0)));
        List<ResourceCalendarService.Interval> week3 = ResourceCalendarService.workingIntervals(
                env, cal, utc("2026-01-12T00:00:00"), utc("2026-01-13T00:00:00"), null);
        eq(1, week3.size());
        eq("2026-01-12T14:00/2026-01-12T17:00", iso(week3.get(0)));
    }

    @Test("Given a weekly calendar from Monday to Friday 09:00 to 17:00; when I schedule 10 hours from Monday 09:00; then the end is Tuesday 11:00; And the next working moment after Saturday 10:00 is Monday 09:00")
    public void durationArithmetic() throws Exception {
        int cal = calendar("UTC", false);
        for (int d = 0; d <= 4; d++) attendance(cal, String.valueOf(d), 9, 17, null, null, null);
        eq(LocalDateTime.parse("2026-01-06T11:00:00"),
                ResourceCalendarService.scheduleEnd(env, cal,
                        utc("2026-01-05T09:00:00"), 600, null));
        eq(LocalDateTime.parse("2026-01-12T09:00:00"),
                ResourceCalendarService.nextWorkingMoment(env, cal,
                        utc("2026-01-10T10:00:00"), null));
        eq("2026-01-06T11:00:00", env.invoke(ResourceCalendarDefs.CALENDAR,
                List.of(cal), "schedule_end", "2026-01-05T09:00:00", 10.0));
    }

    @Test("Given a weekly calendar with Monday to Friday attendance from 09:00 to 17:00; when I declare invalid attendance, leave, timezone or unbounded interval inputs; then bounded IllegalArgumentException errors are raised and the registry generation is unchanged")
    public void invalidInputsFailClosed() throws Exception {
        long generation = mgr.generation();
        int cal = calendar("UTC", false);
        throwsOf(IllegalArgumentException.class, () -> attendance(cal, "0", 10, 10, null, null, null));
        throwsOf(IllegalArgumentException.class, () -> attendance(cal, "0", -1, 5, null, null, null));
        throwsOf(IllegalArgumentException.class, () -> attendance(cal, "0", 9, 25, null, null, null));
        throwsOf(IllegalArgumentException.class, () -> attendance(cal, "0", 9, 17, null, "2026-01-10", "2026-01-05"));
        throwsOf(IllegalArgumentException.class, () -> leave(cal, null, null,
                "2026-01-05T13:00:00", "2026-01-05T12:00:00"));
        throwsOf(IllegalArgumentException.class, () -> calendar("Mars/Olympus", false));
        throwsOf(IllegalArgumentException.class, () -> ResourceCalendarService.workingIntervals(
                env, cal, utc("2026-01-10T00:00:00"), utc("2026-01-05T00:00:00"), null));
        throwsOf(IllegalArgumentException.class, () -> ResourceCalendarService.workingIntervals(
                env, cal, utc("2026-01-05T00:00:00"), utc("2040-01-05T00:00:00"), null));
        throwsOf(IllegalArgumentException.class, () -> ResourceCalendarService.scheduleEnd(
                env, cal, utc("2026-01-05T09:00:00"), 0, null));
        eq(generation, mgr.generation());
    }

    @Test("Given two calendars in different companies and a global leave for the first company; when I query working hours on both calendars and check company consistency; then only the first company calendar is affected by the global leave; And a non-superuser cannot create a calendar referencing the other company")
    public void companyIsolation() throws Exception {
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int c1 = BddSupport.resCompany(env, "Alpha", currency);
        int c2 = BddSupport.resCompany(env, "Beta", currency);
        int cal1 = env.create(ResourceCalendarDefs.CALENDAR,
                Map.of("name", "Alpha Calendar", "company_id", c1));
        int cal2 = env.create(ResourceCalendarDefs.CALENDAR,
                Map.of("name", "Beta Calendar", "company_id", c2));
        for (int cal : List.of(cal1, cal2))
            attendance(cal, "0", 9, 17, null, null, null);
        leave(null, c1, null, "2026-01-05T12:00:00", "2026-01-05T13:00:00");
        LocalDateTime start = utc("2026-01-05T00:00:00");
        LocalDateTime end = utc("2026-01-06T00:00:00");
        numEq(7.0, ResourceCalendarService.workedHours(env, cal1, start, end, null));
        numEq(8.0, ResourceCalendarService.workedHours(env, cal2, start, end, null));

        BddSupport.resUser(env, "owner", "Owner", c1, List.of());
        int uid = BddSupport.resUser(env, "alice", "Alice", c1, List.of());
        isTrue(uid > Env.SUPERUSER_ID);
        for (String model : List.of(ResourceCalendarDefs.CALENDAR,
                ResourceCalendarDefs.ATTENDANCE, ResourceCalendarDefs.LEAVES)) {
            Map<String, Object> aclVals = new LinkedHashMap<>();
            aclVals.put("name", "calendar " + model + " read create");
            aclVals.put("model_id", BddSupport.modelId(env, model));
            aclVals.put("active", true);
            aclVals.put("perm_read", true);
            aclVals.put("perm_create", true);
            env.create(AclDefs.IR_MODEL_ACCESS, aclVals);
        }
        Env user = new Env(mgr.current(), store, uid, new AclService());
        numEq(7.0, ResourceCalendarService.workedHours(user, cal1, start, end, null));
        throwsOf(IllegalArgumentException.class, () -> user.create(ResourceCalendarDefs.CALENDAR,
                Map.of("name", "Cross Company", "company_id", c2)));
    }
}
