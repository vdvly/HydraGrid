package hydragrid.test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Runs the @Test methods of the given classes, each in a fresh instance, in name order, and prints
 * PASS / FAIL per test. A test running longer than its timeout fails. Exit code 0 only if all passed.
 * test.sh starts one JVM per test class, so tests that bind fixed ports or set JVM-wide
 * properties cannot affect each other.
 */
public final class TestRunner {
    public static void main(String[] args) throws Exception {
        int passed = 0;
        List<String> failed = new ArrayList<>();
        for (String className : args) {
            Class<?> cls = Class.forName(className);
            List<Method> tests = new ArrayList<>();
            for (Method m : cls.getDeclaredMethods()) {
                if (m.isAnnotationPresent(Test.class)) {
                    if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                        throw new IllegalStateException(className + "." + m.getName() + " must be public with no parameters");
                    }
                    tests.add(m);
                }
            }
            if (tests.isEmpty()) throw new IllegalStateException(className + " has no @Test methods");
            tests.sort(Comparator.comparing(Method::getName));
            for (Method m : tests) {
                String name = cls.getSimpleName() + "." + m.getName();
                Throwable error = run(cls, m);
                if (error == null) {
                    passed++;
                } else {
                    failed.add(name);
                    System.out.println("FAIL  " + name + ": " + error);
                    error.printStackTrace(System.out);
                }
            }
        }
        System.out.println("RESULT " + passed + " passed, " + failed.size() + " failed" + (failed.isEmpty() ? "" : " " + failed));
        // Explicit exit: RMI threads or a timed-out test may still be running. Shutdown hooks kill child JVMs.
        System.exit(failed.isEmpty() ? 0 : 1);
    }

    /** Runs one test in its own thread so a hang becomes a failure instead of blocking the suite. */
    private static Throwable run(Class<?> cls, Method m) throws InterruptedException {
        int timeout = m.getAnnotation(Test.class).timeoutSeconds();
        Throwable[] error = new Throwable[1];
        long start = System.nanoTime();
        Thread t = new Thread(() -> {
            try {
                m.invoke(cls.getDeclaredConstructor().newInstance());
            } catch (InvocationTargetException e) {
                error[0] = e.getCause();
            } catch (ReflectiveOperationException e) {
                error[0] = e;
            }
        }, "test-" + m.getName());
        t.setDaemon(true);
        t.start();
        t.join(timeout * 1000L);
        long ms = (System.nanoTime() - start) / 1_000_000;
        if (t.isAlive()) return new AssertionError("timed out after " + timeout + " s");
        if (error[0] == null) System.out.println("PASS  " + cls.getSimpleName() + "." + m.getName() + " (" + ms + " ms)");
        return error[0];
    }
}
