package hydragrid;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Logs every line to stdout and, if the environment variable HYDRA_SYSLOG=host:port is set,
 * also to a syslog server as an RFC3164 message over UDP (plain DatagramSocket, no library):
 *   <PRI>Nov 29 09:07:54 hydra-worker1 hydragrid: [worker1] message
 */
public final class SyslogLogger {
    private static final int FACILITY_LOCAL0 = 16;
    private static final int ERR = 3, WARNING = 4, INFO = 6;   // syslog severities
    private static final DateTimeFormatter CONSOLE_TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    // RFC3164 timestamp, e.g. "Nov  9 14:03:07": English month, day padded with a space.
    private static final DateTimeFormatter SYSLOG_TIME = DateTimeFormatter.ofPattern("MMM ppd HH:mm:ss", Locale.ENGLISH);
    private static final String TARGET = System.getenv("HYDRA_SYSLOG");   // e.g. "rsyslog:514", null = off
    private static final String HOST = hostName();
    private static volatile String source = "hydragrid";
    private static DatagramSocket socket;

    private SyslogLogger() {}

    public static void setSource(String name) { source = name; }
    public static void info(String msg) { log(INFO, "", msg); }
    public static void warn(String msg) { log(WARNING, "WARNING ", msg); }
    public static void error(String msg) { log(ERR, "ERROR ", msg); }

    /** Logs a fatal error and exits. Needed because RMI threads would keep a failed JVM alive. */
    public static void die(String what, Throwable e) {
        error(what + ": " + e);
        e.printStackTrace();
        System.exit(1);
    }

    /** The innermost cause,e.g. "java.net.ConnectException: Connection refused" instead of RMI's wrappers. */
    public static String rootCause(Throwable e) {
        while (e.getCause() != null) e = e.getCause();
        return e.toString();
    }

    private static synchronized void log(int severity, String label, String msg) {
        String line = "[" + source + "] " + label + msg;
        (severity == ERR ? System.err : System.out).println(LocalDateTime.now().format(CONSOLE_TIME) + " " + line);
        if (TARGET == null) return;
        String packet = "<" + (FACILITY_LOCAL0 * 8 + severity) + ">"
                + LocalDateTime.now().format(SYSLOG_TIME) + " " + HOST + " hydragrid: " + line;
        try {
            if (socket == null) socket = new DatagramSocket();
            String[] hostPort = TARGET.split(":");
            byte[] bytes = packet.getBytes(StandardCharsets.UTF_8);
            // Resolved on each send (the JVM caches DNS), so a late-starting rsyslog is picked up.
            socket.send(new DatagramPacket(bytes, bytes.length,
                    new InetSocketAddress(hostPort[0], Integer.parseInt(hostPort[1]))));
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("SyslogLogger: could not send to " + TARGET + ": " + e);
        }
    }

    private static String hostName() {
        String h = System.getenv("HOSTNAME");   // set by Docker to the container hostname
        if (h != null && !h.isBlank()) return h;
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "unknown-host";
        }
    }
}
