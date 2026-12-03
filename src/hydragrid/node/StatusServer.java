package hydragrid.node;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import hydragrid.SyslogLogger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Small read-only HTTP endpoint of a node (JDK built-in HTTP server):
 *   GET /status   JSON snapshot of the node (id, role, job progress, workers...)
 *   GET /metrics  the same numbers in Prometheus text format, scraped by Prometheus
 * Nothing here changes the node's state.
 */
public final class StatusServer {
    private final HttpServer server;

    /** port 0 = any free port (tests); see port(). */
    public StatusServer(int port, Supplier<Map<String, Object>> status, Supplier<String> metrics) throws IOException {
        server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/status", ex -> reply(ex, "application/json", () -> Json.write(status.get())));
        server.createContext("/metrics", ex -> reply(ex, "text/plain; version=0.0.4; charset=utf-8", metrics));
        server.setExecutor(Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "status-http");
            t.setDaemon(true);
            return t;
        }));
        server.start();
        SyslogLogger.info("Status HTTP on :" + port() + " (/status, /metrics)");
    }

    public int port() { return server.getAddress().getPort(); }

    public void stop() { server.stop(0); }

    private static void reply(HttpExchange ex, String type, Supplier<String> body) throws IOException {
        try (ex) {
            if (!ex.getRequestMethod().equals("GET") || !isExact(ex)) {
                ex.sendResponseHeaders(ex.getRequestMethod().equals("GET") ? 404 : 405, -1);
                return;
            }
            byte[] bytes;
            int code = 200;
            try {
                bytes = body.get().getBytes(StandardCharsets.UTF_8);
            } catch (RuntimeException e) {   // report it, do not hide it behind an empty 200
                SyslogLogger.error("Status endpoint " + ex.getRequestURI() + " failed: " + e);
                bytes = ("error: " + e).getBytes(StandardCharsets.UTF_8);
                code = 500;
                type = "text/plain; charset=utf-8";
            }
            ex.getResponseHeaders().set("Content-Type", type);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    /** "/status" matches the context "/status" but so would "/status/x": only the exact path is served. */
    private static boolean isExact(HttpExchange ex) {
        return ex.getRequestURI().getPath().equals(ex.getHttpContext().getPath());
    }

    /** Parses the --httpPort option: a port number (0 = any free port) or "off". Returns -1 for off. */
    public static int parsePort(String value) {
        if (value.equals("off")) return -1;
        int p = Integer.parseInt(value);
        if (p < 0 || p > 65535) throw new IllegalArgumentException("--httpPort must be 0-65535 or 'off', got " + value);
        return p;
    }
}
