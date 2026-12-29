package jodoo.core.expr;

import jodoo.core.meta.FieldType;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.WeekFields;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Odoo date/datetime read_group granularities and field-expression number
 * properties. Values are interpreted in the deterministic context timezone
 * (valid IANA identifier, otherwise UTC); DATE values never shift with timezone.
 */
public final class Temporal {
    private static final Set<String> GRANULARITIES = Set.of("day", "week", "month", "quarter", "year");
    private static final Set<String> PROPERTIES = Set.of(
            "year_number", "quarter_number", "month_number", "iso_week_number",
            "day_of_week", "day_of_month", "day_of_year",
            "hour_number", "minute_number", "second_number");
    private static final Set<String> DATE_PROPERTIES = Set.of(
            "year_number", "quarter_number", "month_number", "iso_week_number",
            "day_of_week", "day_of_month", "day_of_year");
    private static final DateTimeFormatter FORMATTED_DAY =
            DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH);
    private static final DateTimeFormatter FORMATTED_MONTH =
            DateTimeFormatter.ofPattern("MMMM uuuu", Locale.ENGLISH);

    private Temporal() {}

    public static boolean isGranularity(String name) {
        return name != null && GRANULARITIES.contains(name);
    }

    public static boolean isProperty(String name) {
        return name != null && PROPERTIES.contains(name);
    }

    public static boolean supports(FieldType type, String property) {
        if (!PROPERTIES.contains(property)) return false;
        return switch (type) {
            case DATETIME -> true;
            case DATE -> DATE_PROPERTIES.contains(property);
            default -> false;
        };
    }

    /** Resolves the context timezone; valid IANA names are honored, anything else falls back to UTC. */
    public static ZoneId zone(Map<String, Object> context) {
        Object raw = context == null ? null : context.get("tz");
        String tz = raw == null ? "" : String.valueOf(raw).trim();
        if (tz.isEmpty() || "UTC".equals(tz)) return ZoneOffset.UTC;
        if (!ZoneId.getAvailableZoneIds().contains(tz)) return ZoneOffset.UTC;
        try {
            return ZoneId.of(tz);
        } catch (RuntimeException e) {
            return ZoneOffset.UTC;
        }
    }

    public static LocalDate dateOf(Object raw) {
        if (raw == null) return null;
        if (raw instanceof LocalDate date) return date;
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public static Instant instantOf(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Instant instant) return instant;
        if (raw instanceof java.util.Date date) return date.toInstant();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return null;
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // fall through to offset and local forms
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // fall through to naive local datetime treated as UTC
        }
        try {
            return java.time.LocalDateTime.parse(text).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static LocalDate toLocalDate(FieldType type, Object raw, ZoneId zone) {
        if (type == FieldType.DATE) return dateOf(raw);
        if (type == FieldType.DATETIME) {
            Instant instant = instantOf(raw);
            return instant == null ? null : instant.atZone(zone).toLocalDate();
        }
        return null;
    }

    public static Object property(FieldType type, Object raw, String property, ZoneId zone) {
        if (raw == null || type == null) return null;
        LocalDate date = toLocalDate(type, raw, zone);
        if (date == null) return null;
        return switch (property) {
            case "year_number" -> date.getYear();
            case "quarter_number" -> (date.getMonthValue() - 1) / 3 + 1;
            case "month_number" -> date.getMonthValue();
            case "iso_week_number" -> date.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear());
            case "day_of_week" -> date.getDayOfWeek().getValue();
            case "day_of_month" -> date.getDayOfMonth();
            case "day_of_year" -> date.getDayOfYear();
            case "hour_number", "minute_number", "second_number" -> {
                if (type != FieldType.DATETIME) {
                    throw new IllegalArgumentException(
                            "date property " + property + " is not supported for DATE");
                }
                ZonedDateTime zoned = instantOf(raw).atZone(zone);
                yield switch (property) {
                    case "hour_number" -> zoned.getHour();
                    case "minute_number" -> zoned.getMinute();
                    default -> zoned.getSecond();
                };
            }
            default -> throw new IllegalArgumentException("unknown date property " + property);
        };
    }

    public static String groupLabel(FieldType type, Object raw, String granularity,
                                    ZoneId zone, int weekStart) {
        if (raw == null || type == null) return null;
        LocalDate date = toLocalDate(type, raw, zone);
        if (date == null) return null;
        return switch (granularity) {
            case "day" -> date.toString();
            case "week" -> startOfWeek(date, weekStart).toString();
            case "month" -> String.format("%04d-%02d", date.getYear(), date.getMonthValue());
            case "quarter" -> String.format("%04d Q%d", date.getYear(), (date.getMonthValue() - 1) / 3 + 1);
            case "year" -> String.format("%04d", date.getYear());
            default -> throw new IllegalArgumentException("unknown date granularity: " + granularity);
        };
    }

    /**
     * Human-readable English label for a read_group granularity label:
     * {@code Jan 1, 2024} (day), {@code Week 1, 2024} (ISO week of the week-start date),
     * {@code January 2024} (month), {@code Q1 2024} (quarter) and {@code 2024} (year).
     * Unknown or malformed labels are returned unchanged.
     */
    public static String formattedLabel(String label, String granularity) {
        if (label == null || granularity == null) return label;
        try {
            return switch (granularity) {
                case "day" -> FORMATTED_DAY.format(LocalDate.parse(label));
                case "week" -> {
                    LocalDate date = LocalDate.parse(label);
                    yield "Week " + date.get(WeekFields.ISO.weekOfWeekBasedYear())
                            + ", " + date.get(WeekFields.ISO.weekBasedYear());
                }
                case "month" -> FORMATTED_MONTH.format(YearMonth.parse(label));
                case "quarter" -> {
                    int marker = label.indexOf(" Q");
                    if (marker <= 0) yield label;
                    yield "Q" + label.substring(marker + 2) + " " + label.substring(0, marker);
                }
                case "year" -> label;
                default -> label;
            };
        } catch (RuntimeException e) {
            return label;
        }
    }

    public static LocalDate startOfWeek(LocalDate date, int weekStart) {
        int first = weekStart < 1 || weekStart > 7 ? 7 : weekStart;
        int diff = Math.floorMod(date.getDayOfWeek().getValue() - first, 7);
        return date.minusDays(diff);
    }

    /** Half-open [start, end) range for a granularity label; datetimes use UTC instants. */
    public static List<String> range(FieldType type, String label, String granularity, ZoneId zone) {
        LocalDate start;
        LocalDate end;
        switch (granularity) {
            case "day" -> { start = LocalDate.parse(label); end = start.plusDays(1); }
            case "week" -> { start = LocalDate.parse(label); end = start.plusDays(7); }
            case "month" -> {
                YearMonth month = YearMonth.parse(label);
                start = month.atDay(1);
                end = start.plusMonths(1);
            }
            case "quarter" -> {
                int marker = label.indexOf(" Q");
                if (marker <= 0) throw new IllegalArgumentException("invalid quarter label: " + label);
                int year = Integer.parseInt(label.substring(0, marker));
                int quarter = Integer.parseInt(label.substring(marker + 2));
                start = LocalDate.of(year, (quarter - 1) * 3 + 1, 1);
                end = start.plusMonths(3);
            }
            case "year" -> { start = LocalDate.of(Integer.parseInt(label), 1, 1); end = start.plusYears(1); }
            default -> throw new IllegalArgumentException("unknown date granularity: " + granularity);
        }
        if (type == FieldType.DATE) return List.of(start.toString(), end.toString());
        return List.of(start.atStartOfDay(zone).toInstant().toString(),
                end.atStartOfDay(zone).toInstant().toString());
    }
}
