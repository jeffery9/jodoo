package jodoo.core.res;

import jodoo.core.expr.Temporal;
import jodoo.core.orm.Env;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.WeekFields;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK, timezone-aware Odoo-style resource calendar scheduling.
 *
 * <p>Attendance hours are wall-clock hours in the calendar's IANA timezone;
 * intervals returned by this service are normalized UTC {@link LocalDateTime}
 * values. All computations are read-only through the caller's {@link Env}, so
 * ACL, company scoping and generation pinning are preserved and a failed
 * validation never changes the registry generation.</p>
 */
public final class ResourceCalendarService {
    public static final String CALENDAR = "resource.calendar";
    public static final String ATTENDANCE = "resource.calendar.attendance";
    public static final String LEAVES = "resource.calendar.leaves";
    public static final String RESOURCE = "resource.resource";

    /** Bounded scan horizon; wider ranges fail closed instead of looping forever. */
    public static final int MAX_SPAN_DAYS = 3660;

    /** Deterministic ISO UTC datetime formatting with seconds. */
    public static final DateTimeFormatter UTC_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** One half-open working or leave interval in UTC. */
    public record Interval(LocalDateTime start, LocalDateTime end) {
        public Interval {
            if (start == null || end == null || !start.isBefore(end))
                throw new IllegalArgumentException("interval start must be before end");
        }

        public boolean overlaps(Interval other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }

        public Interval clip(Interval window) {
            LocalDateTime s = start.isAfter(window.start) ? start : window.start;
            LocalDateTime e = end.isBefore(window.end) ? end : window.end;
            return s.isBefore(e) ? new Interval(s, e) : null;
        }

        public long seconds() { return Duration.between(start, end).getSeconds(); }

        public Map<String, Object> toMap() {
            return Map.of("date_from", UTC_FORMAT.format(start), "date_to", UTC_FORMAT.format(end));
        }
    }

    private ResourceCalendarService() {}

    /** Validates an IANA timezone identifier and returns its ZoneId. */
    public static ZoneId validateTimezone(String tz) {
        if (tz == null || tz.isBlank())
            throw new IllegalArgumentException("calendar timezone is required");
        try {
            return ZoneId.of(tz.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("unknown calendar timezone: " + tz);
        }
    }

    /** Validates wall-clock attendance bounds in hours; hour_to < hour_from means overnight. */
    public static void validateAttendance(double hourFrom, double hourTo) {
        if (!Double.isFinite(hourFrom) || !Double.isFinite(hourTo)
                || hourFrom < 0 || hourTo < 0 || hourFrom > 24 || hourTo > 24
                || hourFrom == hourTo)
            throw new IllegalArgumentException("attendance requires 0 <= hour <= 24 and hour_from != hour_to");
    }

    /** Validates a half-open UTC query window and its bounded span. */
    public static void validateRange(LocalDateTime start, LocalDateTime end) {
        if (start == null || end == null || !start.isBefore(end))
            throw new IllegalArgumentException("invalid interval range");
        if (Duration.between(start, end).toDays() > MAX_SPAN_DAYS)
            throw new IllegalArgumentException("interval range exceeds bounded horizon");
    }

    /** Returns sorted, merged working intervals clipped to {@code [start, end)}. */
    public static List<Interval> workingIntervals(Env env, int calendarId, LocalDateTime start,
                                                   LocalDateTime end, Integer resourceId) {
        validateRange(start, end);
        Map<String, Object> calendar = calendar(env, calendarId);
        ZoneId zone = validateTimezone(str(calendar.get("tz")));
        boolean twoWeeks = bool(calendar.get("two_weeks_calendar"));
        Interval window = new Interval(start, end);
        List<Interval> raw = new ArrayList<>();
        for (Map<String, Object> a : attendances(env, calendarId)) {
            if ("line_section".equals(a.get("display_type"))
                    || "line_note".equals(a.get("display_type"))) continue;
            double hourFrom = num(a.get("hour_from"));
            double hourTo = num(a.get("hour_to"));
            validateAttendance(hourFrom, hourTo);
            LocalDate dateFrom = Temporal.dateOf(a.get("date_from"));
            LocalDate dateTo = Temporal.dateOf(a.get("date_to"));
            if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo))
                throw new IllegalArgumentException("attendance date_from must precede date_to");
            Integer weekType = optionalInt(a.get("week_type"));
            Integer dayOfWeek = optionalInt(a.get("dayofweek"));
            if (dayOfWeek != null && (dayOfWeek < 0 || dayOfWeek > 6))
                throw new IllegalArgumentException("attendance dayofweek must be 0..6");
            LocalDate from = start.atZone(zone).toLocalDate().minusDays(1);
            LocalDate to = end.atZone(zone).toLocalDate().plusDays(1);
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                if (dayOfWeek != null && day.getDayOfWeek().getValue() - 1 != dayOfWeek) continue;
                if (dateFrom != null && day.isBefore(dateFrom)) continue;
                if (dateTo != null && day.isAfter(dateTo)) continue;
                if (twoWeeks && weekType != null
                        && day.get(WeekFields.ISO.weekOfWeekBasedYear()) % 2 != weekType) continue;
                LocalDateTime localStart = day.atStartOfDay().plusSeconds(hoursToSeconds(hourFrom));
                LocalDateTime localEnd = (hourTo < hourFrom ? day.plusDays(1) : day)
                        .atStartOfDay().plusSeconds(hoursToSeconds(hourTo));
                Interval utc = new Interval(
                        localStart.atZone(zone).toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime(),
                        localEnd.atZone(zone).toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime());
                Interval clipped = utc.clip(window);
                if (clipped != null) raw.add(clipped);
            }
        }
        return subtract(merge(raw), leaveIntervals(env, calendarId, start, end, resourceId));
    }

    /** Returns sorted, merged leave intervals clipped to {@code [start, end)}. */
    public static List<Interval> leaveIntervals(Env env, int calendarId, LocalDateTime start,
                                                 LocalDateTime end, Integer resourceId) {
        validateRange(start, end);
        Interval window = new Interval(start, end);
        List<Interval> out = new ArrayList<>();
        Integer companyId = optionalInt(calendar(env, calendarId).get("company_id"));
        for (Map<String, Object> row : env.searchRead(LEAVES, List.of(),
                List.of("calendar_id", "company_id", "resource_id", "date_from", "date_to"))) {
            Integer rowCalendar = optionalInt(row.get("calendar_id"));
            if (rowCalendar != null && rowCalendar != calendarId) continue;
            Integer rowCompany = optionalInt(row.get("company_id"));
            if (rowCalendar == null && rowCompany != null && !rowCompany.equals(companyId)) continue;
            Integer rowResource = optionalInt(row.get("resource_id"));
            if (rowResource != null && !rowResource.equals(resourceId)) continue;
            LocalDateTime from = utc(row.get("date_from"));
            LocalDateTime to = utc(row.get("date_to"));
            if (from == null || to == null || !from.isBefore(to))
                throw new IllegalArgumentException("leave date_from must precede date_to");
            Interval clipped = new Interval(from, to).clip(window);
            if (clipped != null) out.add(clipped);
        }
        return merge(out);
    }

    /** Total worked hours within {@code [start, end)}. */
    public static double workedHours(Env env, int calendarId, LocalDateTime start,
                                     LocalDateTime end, Integer resourceId) {
        long seconds = 0;
        for (Interval iv : workingIntervals(env, calendarId, start, end, resourceId))
            seconds += iv.seconds();
        return jodoo.core.expr.DecimalMath.divide(seconds, 3600);
    }

    /** Number of distinct calendar-local dates containing worked time. */
    public static int workedDays(Env env, int calendarId, LocalDateTime start,
                                 LocalDateTime end, Integer resourceId) {
        ZoneId zone = validateTimezone(str(calendar(env, calendarId).get("tz")));
        Set<LocalDate> days = new LinkedHashSet<>();
        for (Interval iv : workingIntervals(env, calendarId, start, end, resourceId)) {
            LocalDate first = iv.start().atZone(zone).toLocalDate();
            LocalDate last = iv.end().minusNanos(1).atZone(zone).toLocalDate();
            for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1))
                days.add(day);
        }
        return days.size();
    }

    /** Start of the first working interval at or after {@code from}. */
    public static LocalDateTime nextWorkingMoment(Env env, int calendarId, LocalDateTime from,
                                                   Integer resourceId) {
        if (from == null) throw new IllegalArgumentException("start is required");
        return workingIntervals(env, calendarId, from, from.plusDays(MAX_SPAN_DAYS), resourceId)
                .stream().findFirst().map(Interval::start)
                .orElseThrow(() -> new IllegalArgumentException("no working interval within horizon"));
    }

    /** Schedules {@code durationMinutes} of working time starting at {@code start}. */
    public static LocalDateTime scheduleEnd(Env env, int calendarId, LocalDateTime start,
                                             long durationMinutes, Integer resourceId) {
        if (start == null || durationMinutes <= 0)
            throw new IllegalArgumentException("start and positive duration are required");
        long remaining = durationMinutes * 60;
        LocalDateTime cursor = start;
        for (Interval iv : workingIntervals(env, calendarId, start,
                start.plusDays(MAX_SPAN_DAYS), resourceId)) {
            LocalDateTime from = iv.start().isAfter(cursor) ? iv.start() : cursor;
            if (!from.isBefore(iv.end())) continue;
            long available = Duration.between(from, iv.end()).getSeconds();
            if (available >= remaining) return from.plusSeconds(remaining);
            remaining -= available;
            cursor = iv.end();
        }
        throw new IllegalArgumentException("cannot schedule duration within bounded horizon");
    }

    /**
     * Parses an ISO UTC datetime, an ISO instant, or a date-only value into a
     * naive UTC {@link LocalDateTime}; malformed values fail closed.
     */
    public static LocalDateTime parseUtc(Object raw) {
        if (raw instanceof LocalDateTime ldt) return ldt;
        if (raw == null) throw new IllegalArgumentException("datetime is required");
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) throw new IllegalArgumentException("datetime is required");
        try {
            return LocalDateTime.parse(text, UTC_FORMAT);
        } catch (RuntimeException ignored) {
            // fall through to date-only and instant forms
        }
        try {
            return LocalDateTime.parse(text);
        } catch (RuntimeException ignored) {
            // fall through
        }
        LocalDate date = Temporal.dateOf(text);
        if (date != null) return date.atStartOfDay();
        Instant instant = Temporal.instantOf(text);
        if (instant != null) return instant.atOffset(ZoneOffset.UTC).toLocalDateTime();
        throw new IllegalArgumentException("invalid UTC datetime: " + raw);
    }

    /** Resolves the {@code calendar_id} of an adopting business record. */
    public static int calendarIdOf(Env env, String model, int recordId) throws Exception {
        List<Map<String, Object>> rows = env.read(model, List.of(recordId), List.of("calendar_id"));
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown " + model + ": " + recordId);
        Integer calendarId = optionalInt(rows.get(0).get("calendar_id"));
        if (calendarId == null)
            throw new IllegalArgumentException(model + " has no working calendar: " + recordId);
        return calendarId;
    }

    /** Resolves the optional {@code resource.resource} link of an adopting record. */
    public static Integer resourceIdOf(Env env, String model, int recordId) throws Exception {
        jodoo.core.meta.Model def = env.model(model);
        if (def == null || !def.fields.containsKey("resource_id")) return null;
        List<Map<String, Object>> rows = env.read(model, List.of(recordId), List.of("resource_id"));
        return rows.isEmpty() ? null : optionalInt(rows.get(0).get("resource_id"));
    }

    /**
     * Single delegation entry for adopting addons ({@code project.resource},
     * {@code hr.employee}). Business models never duplicate working-hour rules.
     */
    public static List<Interval> workingIntervalsFor(Env env, String model, int recordId,
                                                      LocalDateTime start, LocalDateTime end)
            throws Exception {
        int calendarId = calendarIdOf(env, model, recordId);
        return workingIntervals(env, calendarId, start, end, resourceIdOf(env, model, recordId));
    }

    /** Delegated worked-hours calculation for an adopting business record. */
    public static double workedHoursFor(Env env, String model, int recordId,
                                        LocalDateTime start, LocalDateTime end) throws Exception {
        long seconds = 0;
        for (Interval iv : workingIntervalsFor(env, model, recordId, start, end))
            seconds += iv.seconds();
        return jodoo.core.expr.DecimalMath.divide(seconds, 3600);
    }

    /** Delegated worked-days calculation for an adopting business record. */
    public static int workedDaysFor(Env env, String model, int recordId,
                                    LocalDateTime start, LocalDateTime end) throws Exception {
        int calendarId = calendarIdOf(env, model, recordId);
        return workedDays(env, calendarId, start, end, resourceIdOf(env, model, recordId));
    }

    /** Delegated next-working-moment calculation for an adopting business record. */
    public static LocalDateTime nextWorkingMomentFor(Env env, String model, int recordId,
                                                     LocalDateTime from) throws Exception {
        int calendarId = calendarIdOf(env, model, recordId);
        return nextWorkingMoment(env, calendarId, from, resourceIdOf(env, model, recordId));
    }

    /** Delegated duration scheduling for an adopting business record. */
    public static LocalDateTime scheduleEndFor(Env env, String model, int recordId,
                                               LocalDateTime start, long durationMinutes)
            throws Exception {
        int calendarId = calendarIdOf(env, model, recordId);
        return scheduleEnd(env, calendarId, start, durationMinutes,
                resourceIdOf(env, model, recordId));
    }

    /** Returns the calendar row as a map, failing closed when missing. */
    public static Map<String, Object> calendar(Env env, int calendarId) {
        List<Map<String, Object>> rows = env.read(CALENDAR, List.of(calendarId), List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown resource.calendar: " + calendarId);
        return rows.get(0);
    }

    private static List<Map<String, Object>> attendances(Env env, int calendarId) {
        return env.searchRead(ATTENDANCE, List.of(List.of("calendar_id", "=", calendarId)),
                List.of("calendar_id", "name", "dayofweek", "hour_from", "hour_to",
                        "date_from", "date_to", "week_type", "display_type"));
    }

    private static List<Interval> merge(List<Interval> intervals) {
        List<Interval> sorted = new ArrayList<>(intervals);
        sorted.sort(Comparator.comparing(Interval::start).thenComparing(Interval::end));
        List<Interval> out = new ArrayList<>();
        for (Interval iv : sorted) {
            if (out.isEmpty()) { out.add(iv); continue; }
            Interval last = out.get(out.size() - 1);
            if (!iv.start().isAfter(last.end()))
                out.set(out.size() - 1, new Interval(last.start(),
                        iv.end().isAfter(last.end()) ? iv.end() : last.end()));
            else out.add(iv);
        }
        return out;
    }

    private static List<Interval> subtract(List<Interval> base, List<Interval> cuts) {
        List<Interval> result = base;
        for (Interval cut : cuts) {
            List<Interval> next = new ArrayList<>();
            for (Interval cur : result) {
                Interval overlap = cur.clip(cut);
                if (overlap == null) { next.add(cur); continue; }
                if (cur.start().isBefore(overlap.start()))
                    next.add(new Interval(cur.start(), overlap.start()));
                if (cur.end().isAfter(overlap.end()))
                    next.add(new Interval(overlap.end(), cur.end()));
            }
            result = next;
        }
        return merge(result);
    }

    private static LocalDateTime utc(Object raw) {
        Instant instant = Temporal.instantOf(raw);
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC).toLocalDateTime();
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    private static double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        return Double.parseDouble(str(o));
    }

    /** Exact decimal hours-to-seconds conversion with HALF_UP rounding. */
    public static long hoursToSeconds(double hours) {
        return (long) jodoo.core.expr.DecimalMath.round(
                jodoo.core.expr.DecimalMath.multiply(hours, 3600), 0);
    }

    /** Exact decimal hours-to-minutes conversion with HALF_UP rounding. */
    public static long hoursToMinutes(double hours) {
        return (long) jodoo.core.expr.DecimalMath.round(
                jodoo.core.expr.DecimalMath.multiply(hours, 60), 0);
    }

    private static boolean bool(Object o) {
        return o instanceof Boolean b ? b : "true".equalsIgnoreCase(str(o)) || "1".equals(str(o));
    }

    private static Integer optionalInt(Object o) {
        if (o == null) return null;
        String s = str(o);
        if (s.isEmpty() || "false".equalsIgnoreCase(s)) return null;
        try { return Integer.valueOf(s); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("invalid integer: " + o); }
    }
}
