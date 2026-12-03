package hydragrid.test;

import java.util.Objects;

/** Assertions for the tests. Each failure throws AssertionError with a readable message. */
public final class Check {
    private Check() {}

    public static void isTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void equal(Object expected, Object actual, String what) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    public static void fail(String message) {
        throw new AssertionError(message);
    }

    /** Runs code that must throw an exception of the given type; returns it. */
    public static <T extends Throwable> T throwsType(Class<T> type, ThrowingRunnable code, String what) {
        try {
            code.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) return type.cast(t);
            throw new AssertionError(what + ": expected " + type.getSimpleName() + " but got " + t, t);
        }
        throw new AssertionError(what + ": expected " + type.getSimpleName() + " but nothing was thrown");
    }

    @FunctionalInterface
    public interface ThrowingRunnable {
        void run() throws Exception;
    }
}
