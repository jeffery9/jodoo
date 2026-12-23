package jodoo.core.test;

import java.util.Collection;
import java.util.Objects;

/** Minimal JDK-only assertion library for the unit test suite. */
public final class Assert {
    private Assert() {}

    @FunctionalInterface
    public interface ThrowingRunnable {
        void run() throws Exception;
    }

    public static void eq(Object actual, Object expected) {
        eq(null, actual, expected);
    }

    public static void eq(String label, Object actual, Object expected) {
        if (!Objects.equals(actual, expected))
            throw new AssertionError((label == null ? "" : label + ": ")
                    + "expected <" + expected + "> but was <" + actual + ">");
    }

    /** Numeric equality without boxing-type sensitivity (Integer vs Double). */
    public static void numEq(Object actual, double expected) {
        numEq(null, actual, expected);
    }

    public static void numEq(String label, Object actual, double expected) {
        if (!(actual instanceof Number n))
            throw new AssertionError((label == null ? "" : label + ": ")
                    + "expected number <" + expected + "> but was <" + actual + ">");
        if (Double.compare(n.doubleValue(), expected) != 0)
            throw new AssertionError((label == null ? "" : label + ": ")
                    + "expected <" + expected + "> but was <" + n.doubleValue() + ">");
    }

    public static void isTrue(boolean actual) { isTrue((String) null, actual); }
    public static void isTrue(String label, boolean actual) {
        if (!actual) throw new AssertionError((label == null ? "" : label + ": ") + "expected true");
    }
    public static void isTrue(boolean actual, String label) { isTrue(label, actual); }

    public static void isFalse(boolean actual) { isFalse((String) null, actual); }
    public static void isFalse(String label, boolean actual) {
        if (actual) throw new AssertionError((label == null ? "" : label + ": ") + "expected false");
    }
    public static void isFalse(boolean actual, String label) { isFalse(label, actual); }

    public static void isNull(Object actual) { isNull(null, actual); }
    public static void isNull(String label, Object actual) {
        if (actual != null) throw new AssertionError((label == null ? "" : label + ": ")
                + "expected null but was <" + actual + ">");
    }

    public static void notNull(Object actual) { notNull((String) null, actual); }
    public static void notNull(String label, Object actual) {
        if (actual == null) throw new AssertionError((label == null ? "" : label + ": ") + "expected non-null");
    }
    public static void notNull(Object actual, String label) { notNull(label, actual); }

    public static void same(Object actual, Object expected) {
        if (actual != expected) throw new AssertionError("expected same instance <" + expected + ">");
    }

    public static void size(Collection<?> actual, int expected) {
        size(null, actual, expected);
    }

    public static void size(String label, Collection<?> actual, int expected) {
        if (actual == null || actual.size() != expected)
            throw new AssertionError((label == null ? "" : label + ": ")
                    + "expected size <" + expected + "> but was <" + (actual == null ? "null" : actual.size()) + ">");
    }

    public static void has(Collection<?> actual, Object element) {
        if (actual == null || !actual.contains(element))
            throw new AssertionError("expected <" + actual + "> to contain <" + element + ">");
    }

    public static Throwable throwsOf(Class<? extends Throwable> type, ThrowingRunnable fn) {
        try {
            fn.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return t;
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
    }

    public static Throwable fails(ThrowingRunnable fn) {
        try {
            fn.run();
        } catch (Throwable t) {
            return t;
        }
        throw new AssertionError("expected an exception but nothing was thrown");
    }
}
