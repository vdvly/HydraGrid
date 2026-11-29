package hydragrid;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** Minimal stdout logger. Phase 3 will also forward every line to rsyslog. */
public final class Log {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static volatile String source = "hydragrid";

    private Log() {}

    public static void setSource(String name) {
        source = name;
    }

    public static void info(String msg) {
        System.out.println(LocalTime.now().format(TIME) + " [" + source + "] " + msg);
    }

    public static void error(String msg) {
        System.err.println(LocalTime.now().format(TIME) + " [" + source + "] ERROR " + msg);
    }
}
