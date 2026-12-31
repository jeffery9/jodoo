package jodoo.core.expr;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Exact decimal wrapper for float arithmetic, comparison, rounding and
 * formatting. All intermediate operations stay in {@link BigDecimal} with
 * HALF_UP quantization (Odoo {@code float_round} semantics); final numeric
 * results return {@code double} to stay compatible with existing field and
 * protocol types.
 */
public final class DecimalMath {
    public static final int MAX_DIGITS = 18;

    private DecimalMath() {}

    /** Converts a finite numeric value to an exact decimal without binary drift. */
    public static BigDecimal of(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal b) return b;
        if (value instanceof Boolean b) return b ? BigDecimal.ONE : BigDecimal.ZERO;
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) throw new IllegalArgumentException("non-finite decimal value: " + d);
            return BigDecimal.valueOf(d);
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f)) throw new IllegalArgumentException("non-finite decimal value: " + f);
            return BigDecimal.valueOf(f.doubleValue());
        }
        if (value instanceof Number n) return new BigDecimal(n.toString());
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid decimal value: " + value, e);
        }
    }

    public static double add(double a, double b) {
        return of(a).add(of(b)).doubleValue();
    }

    public static double subtract(double a, double b) {
        return of(a).subtract(of(b)).doubleValue();
    }

    public static double multiply(double a, double b) {
        return of(a).multiply(of(b)).doubleValue();
    }

    /** Divides with HALF_UP quantization; returns 0 when the divisor is zero. */
    public static double divide(double a, double b, int digits) {
        BigDecimal divisor = of(b);
        if (divisor.signum() == 0) return 0.0;
        int scale = checkDigits(digits);
        return of(a).divide(divisor, scale, RoundingMode.HALF_UP).doubleValue();
    }

    public static double divide(double a, double b) {
        return divide(a, b, MAX_DIGITS);
    }

    /** Odoo float_round: exact decimal quantize with HALF_UP. */
    public static double round(double value, int digits) {
        return of(value).setScale(checkDigits(digits), RoundingMode.HALF_UP).doubleValue();
    }

    /** Rounds to a multiple of the currency quantum with HALF_UP. */
    public static double roundTo(double value, double quantum) {
        BigDecimal q = of(quantum);
        if (q.signum() <= 0) throw new IllegalArgumentException("rounding quantum must be positive");
        return of(value).divide(q, 0, RoundingMode.HALF_UP).multiply(q).doubleValue();
    }

    public static int compare(Object a, Object b) {
        return of(a).compareTo(of(b));
    }

    public static boolean equals(Object a, Object b) {
        return compare(a, b) == 0;
    }

    /** Exact decimal comparison with Odoo's loose coercion fallback for non-decimal text. */
    public static int compareLoose(Object a, Object b) {
        try { return compare(a, b); }
        catch (IllegalArgumentException ignored) {
            return Double.compare(Values.num(a), Values.num(b));
        }
    }

    public static boolean equalsLoose(Object a, Object b) {
        return compareLoose(a, b) == 0;
    }

    /** Formats with fixed decimal digits as an exact plain string (no binary float formatting). */
    public static String format(Object value, int digits) {
        return of(value).setScale(checkDigits(digits), RoundingMode.HALF_UP).toPlainString();
    }

    private static int checkDigits(int digits) {
        if (digits < 0 || digits > MAX_DIGITS)
            throw new IllegalArgumentException("digits out of range 0.." + MAX_DIGITS + ": " + digits);
        return digits;
    }
}
