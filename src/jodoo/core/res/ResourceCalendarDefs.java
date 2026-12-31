package jodoo.core.res;

import jodoo.core.expr.Temporal;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Declarative Odoo-style resource calendar models: calendars, weekly and
 * date-bounded attendances, company and resource leaves, and bookable
 * resources. Opt-in via {@code jodoo.core.http.RegistryPresets.withResModels}.
 * All scheduling delegates to {@link ResourceCalendarService}.
 */
public final class ResourceCalendarDefs {
    public static final String CALENDAR = ResourceCalendarService.CALENDAR;
    public static final String ATTENDANCE = ResourceCalendarService.ATTENDANCE;
    public static final String LEAVES = ResourceCalendarService.LEAVES;
    public static final String RESOURCE = ResourceCalendarService.RESOURCE;

    private ResourceCalendarDefs() {}

    public static List<ModelDef> defs() {
        return List.of(calendar(), attendance(), leaves(), resource());
    }

    private static ModelDef calendar() {
        return ModelDef.define("base", CALENDAR)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("cascade").build())
                .field(FieldDef.of("tz", FieldType.CHAR).defaultValue("UTC").required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("hours_per_day", FieldType.FLOAT).defaultValue(8.0).build())
                .field(FieldDef.of("hours_per_week", FieldType.FLOAT).defaultValue(40.0).build())
                .field(FieldDef.of("flexible_hours", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("two_weeks_calendar", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("attendance_ids", FieldType.ONE2MANY)
                        .comodel(ATTENDANCE).inverse("calendar_id").build())
                .field(FieldDef.of("leave_ids", FieldType.ONE2MANY)
                        .comodel(LEAVES).inverse("calendar_id").build())
                .constraint(List.of("tz"), "_check_tz")
                .constraint(List.of("hours_per_day", "hours_per_week"), "_check_hours")
                .method("get_working_intervals", (c, a) -> {
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (ResourceCalendarService.Interval iv : ResourceCalendarService.workingIntervals(
                            Env.of(c.env), firstId(c.ids), utc(arg(a, 0)), utc(arg(a, 1)),
                            optionalId(arg(a, 2))))
                        out.add(iv.toMap());
                    return out;
                })
                .method("get_worked_hours", (c, a) -> ResourceCalendarService.workedHours(
                        Env.of(c.env), firstId(c.ids), utc(arg(a, 0)), utc(arg(a, 1)),
                        optionalId(arg(a, 2))))
                .method("get_work_days", (c, a) -> ResourceCalendarService.workedDays(
                        Env.of(c.env), firstId(c.ids), utc(arg(a, 0)), utc(arg(a, 1)),
                        optionalId(arg(a, 2))))
                .method("next_working_moment", (c, a) -> ResourceCalendarService.UTC_FORMAT.format(
                        ResourceCalendarService.nextWorkingMoment(
                                Env.of(c.env), firstId(c.ids), utc(arg(a, 0)), optionalId(arg(a, 1)))))
                .method("schedule_end", (c, a) -> ResourceCalendarService.UTC_FORMAT.format(
                        ResourceCalendarService.scheduleEnd(
                                Env.of(c.env), firstId(c.ids), utc(arg(a, 0)),
                                ResourceCalendarService.hoursToMinutes(num(arg(a, 1))), optionalId(arg(a, 2)))))
                .method("_check_tz", (c, a) -> {
                    ResourceCalendarService.validateTimezone(str(c.env.read(CALENDAR, firstId(c.ids), "tz")));
                    return true;
                })
                .method("_check_hours", (c, a) -> {
                    double day = num(c.env.read(CALENDAR, firstId(c.ids), "hours_per_day"));
                    double week = num(c.env.read(CALENDAR, firstId(c.ids), "hours_per_week"));
                    if (!Double.isFinite(day) || day <= 0 || day > 24
                            || !Double.isFinite(week) || week <= 0 || week > 168)
                        throw new IllegalArgumentException("invalid calendar hours_per_day or hours_per_week");
                    return true;
                })
                .build();
    }

    private static ModelDef attendance() {
        return ModelDef.define("base", ATTENDANCE)
                .recName("name")
                .field(FieldDef.of("calendar_id", FieldType.MANY2ONE)
                        .comodel(CALENDAR).required(true).ondelete("cascade").build())
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("dayofweek", FieldType.SELECTION)
                        .selection("0", "1", "2", "3", "4", "5", "6").build())
                .field(FieldDef.of("hour_from", FieldType.FLOAT).required(true).build())
                .field(FieldDef.of("hour_to", FieldType.FLOAT).required(true).build())
                .field(FieldDef.of("date_from", FieldType.DATE).build())
                .field(FieldDef.of("date_to", FieldType.DATE).build())
                .field(FieldDef.of("week_type", FieldType.SELECTION)
                        .selection("0", "1").build())
                .field(FieldDef.of("display_type", FieldType.SELECTION)
                        .selection("line_section", "line_note").build())
                .constraint(List.of("hour_from", "hour_to"), "_check_hours")
                .constraint(List.of("date_from", "date_to"), "_check_dates")
                .method("_check_hours", (c, a) -> {
                    ResourceCalendarService.validateAttendance(
                            num(c.env.read(ATTENDANCE, firstId(c.ids), "hour_from")),
                            num(c.env.read(ATTENDANCE, firstId(c.ids), "hour_to")));
                    return true;
                })
                .method("_check_dates", (c, a) -> {
                    var from = Temporal.dateOf(c.env.read(ATTENDANCE, firstId(c.ids), "date_from"));
                    var to = Temporal.dateOf(c.env.read(ATTENDANCE, firstId(c.ids), "date_to"));
                    if (from != null && to != null && from.isAfter(to))
                        throw new IllegalArgumentException("attendance date_from must precede date_to");
                    return true;
                })
                .build();
    }

    private static ModelDef leaves() {
        return ModelDef.define("base", LEAVES)
                .recName("name")
                .field(FieldDef.of("calendar_id", FieldType.MANY2ONE)
                        .comodel(CALENDAR).ondelete("cascade").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("cascade").build())
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("date_from", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("date_to", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("resource_id", FieldType.MANY2ONE)
                        .comodel(RESOURCE).ondelete("cascade").build())
                .field(FieldDef.of("time_type", FieldType.SELECTION)
                        .selection("leave", "other").defaultValue("leave").build())
                .constraint(List.of("date_from", "date_to"), "_check_dates")
                .method("_check_dates", (c, a) -> {
                    var from = Temporal.instantOf(c.env.read(LEAVES, firstId(c.ids), "date_from"));
                    var to = Temporal.instantOf(c.env.read(LEAVES, firstId(c.ids), "date_to"));
                    if (from == null || to == null || !from.isBefore(to))
                        throw new IllegalArgumentException("leave date_from must precede date_to");
                    return true;
                })
                .build();
    }

    private static ModelDef resource() {
        return ModelDef.define("base", RESOURCE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("calendar_id", FieldType.MANY2ONE)
                        .comodel(CALENDAR).ondelete("set_null").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("cascade").build())
                .field(FieldDef.of("resource_type", FieldType.SELECTION)
                        .selection("human", "equipment", "facility").defaultValue("human").build())
                .field(FieldDef.of("time_efficiency", FieldType.FLOAT).defaultValue(1.0).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .method("get_working_intervals", (c, a) -> {
                    int calendarId = calendarForResource(c.env, firstId(c.ids));
                    List<Map<String, Object>> out = new ArrayList<>();
                    for (ResourceCalendarService.Interval iv : ResourceCalendarService.workingIntervals(
                            Env.of(c.env), calendarId, utc(arg(a, 0)), utc(arg(a, 1)), firstId(c.ids)))
                        out.add(iv.toMap());
                    return out;
                })
                .method("schedule_end", (c, a) -> {
                    int calendarId = calendarForResource(c.env, firstId(c.ids));
                    return ResourceCalendarService.UTC_FORMAT.format(
                            ResourceCalendarService.scheduleEnd(Env.of(c.env), calendarId,
                                    utc(arg(a, 0)), ResourceCalendarService.hoursToMinutes(num(arg(a, 1))), firstId(c.ids)));
                })
                .build();
    }

    private static int calendarForResource(jodoo.core.meta.CallContext ctx, int resourceId) {
        Object raw = ctx.read(RESOURCE, resourceId, "calendar_id");
        Integer id = optionalId(raw);
        if (id == null) throw new IllegalArgumentException("resource has no calendar: " + resourceId);
        return id;
    }

    private static Object arg(Object[] args, int index) {
        return args != null && args.length > index ? args[index] : null;
    }

    private static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
    }

    private static Integer optionalId(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Number n) return n.intValue();
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "false".equalsIgnoreCase(s)) return null;
        try { return Integer.valueOf(s); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("invalid id: " + raw); }
    }

    private static double num(Object raw) {
        if (raw instanceof Number n) return n.doubleValue();
        return Double.parseDouble(String.valueOf(raw).trim());
    }

    private static String str(Object raw) { return raw == null ? "" : String.valueOf(raw).trim(); }

    /** Parses a UTC interval bound from ISO text, LocalDateTime or Instant. */
    private static LocalDateTime utc(Object raw) {
        if (raw == null) throw new IllegalArgumentException("datetime bound is required");
        if (raw instanceof LocalDateTime dt) return dt;
        Instant instant = Temporal.instantOf(raw);
        if (instant == null) throw new IllegalArgumentException("invalid datetime bound: " + raw);
        return instant.atOffset(ZoneOffset.UTC).toLocalDateTime();
    }
}
