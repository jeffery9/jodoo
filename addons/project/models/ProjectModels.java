package jodoo.addons.project.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * Compiled Java entry point for the {@code project} addon; models are JDM
 * model classes. Shared validation helpers stay here so every method layer
 * enforces the same Odoo-style contracts.
 */
public final class ProjectModels implements AddonCode {
    @Override
    public String addon() { return "project"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(ProjectService.class, ProjectResource.class, ProjectProject.class,
                ProjectTask.class, ProjectAssignment.class, ProjectDependency.class,
                ProjectResourceAvailability.class, ProjectEnvironmentConstraint.class);
    }

    static String cleanName(Object raw) {
        String name = trimmed(raw);
        if (name.isEmpty()) throw new IllegalArgumentException("task name is required");
        return name;
    }

    static int days(Object raw) {
        if (raw == null) throw new IllegalArgumentException("days is required");
        int days;
        try {
            days = Integer.parseInt(String.valueOf(raw));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("days must be an integer");
        }
        if (days < 1 || days > 365)
            throw new IllegalArgumentException("days must be between 1 and 365");
        return days;
    }

    static String trimmed(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    static String requiredName(Object raw, String label) {
        String name = trimmed(raw);
        if (name.isEmpty()) throw new IllegalArgumentException(label + " is required");
        return name;
    }

    static double number(Object raw, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " is required");
        if (raw instanceof Number n) return n.doubleValue();
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) throw new IllegalArgumentException(label + " is required");
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a number");
        }
    }

    static double positiveHours(Object raw) {
        double hours = number(raw, "hours");
        if (!Double.isFinite(hours) || hours <= 0)
            throw new IllegalArgumentException("hours must be positive");
        if (hours > 8760) throw new IllegalArgumentException("hours is too large");
        return hours;
    }

    static double optionalHours(Object raw, double fallback) {
        return raw == null ? fallback : positiveHours(raw);
    }

    static void validatePositive(Object raw, String label) {
        if (raw == null) return;
        double value = number(raw, label);
        if (!Double.isFinite(value) || value <= 0)
            throw new IllegalArgumentException(label + " must be positive");
    }

    static void validateNonNegative(Object raw, String label) {
        if (raw == null) return;
        double value = number(raw, label);
        if (!Double.isFinite(value) || value < 0)
            throw new IllegalArgumentException(label + " cannot be negative");
    }

    static void validateDateRange(Object start, Object end) {
        String fromText = trimmed(start);
        String toText = trimmed(end);
        if (fromText.isEmpty() || toText.isEmpty()) return;
        LocalDate from;
        LocalDate to;
        try {
            from = LocalDate.parse(fromText);
            to = LocalDate.parse(toText);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid date range");
        }
        if (to.isBefore(from))
            throw new IllegalArgumentException("date_end cannot be before date_start");
    }

    static double round2(double value) {
        return DecimalMath.round(value, 2);
    }

    static int relationId(Object raw, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " is required");
        if (raw instanceof String s) {
            String text = s.trim();
            if (text.isEmpty()) throw new IllegalArgumentException(label + " is required");
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(label + " must be an integer");
            }
        }
        List<Integer> ids = Values.idsOf(raw);
        if (ids.isEmpty()) throw new IllegalArgumentException(label + " is required");
        return ids.get(0);
    }

    static Integer optionalRelation(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String s) {
            String text = s.trim();
            if (text.isEmpty()) return null;
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        List<Integer> ids = Values.idsOf(raw);
        return ids.isEmpty() ? null : ids.get(0);
    }

    static Object argOrKw(Object[] args, int index, String key) {
        if (args.length == 0) return null;
        if (args.length == 1 && args[0] instanceof Map<?, ?> kw && kw.containsKey(key))
            return kw.get(key);
        if (args.length > index && args[index] != null) return args[index];
        if (args[args.length - 1] instanceof Map<?, ?> kw) return kw.get(key);
        return null;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> firstMap(Object[] args) {
        return args.length > 0 && args[0] instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
    }

    static Object firstArgOrKw(Object[] args, String key) {
        Object raw = args.length > 0 ? args[0] : null;
        if (raw == null && args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            return kw.get(key);
        return raw;
    }
}
