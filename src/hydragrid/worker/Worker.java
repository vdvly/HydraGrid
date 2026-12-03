package hydragrid.worker;

import hydragrid.Args;
import hydragrid.MasterService;
import hydragrid.Net;
import hydragrid.SyslogLogger;
import hydragrid.Task;
import hydragrid.fractal.Fractal;
import hydragrid.fractal.Fractals;
import hydragrid.node.NodeIdentity;
import hydragrid.node.StatusServer;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.security.Security;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A worker ("head"): registers with the master over RMI, then loops
 * requestTask -> compute -> upload the result over TCP (pull model).
 * The worker connects to the master's TCP listener, so it needs no server socket itself.
 * A separate thread sends a heartbeat every 2 s, even while a tile is being computed.
 * If the master goes away (or declares this worker dead), the worker waits and registers again.
 */
public final class Worker {
    private static final long HEARTBEAT_INTERVAL_MS = 2_000;

    private final String id;
    private final String masterHost;
    private volatile MasterService master;   // null while disconnected
    private volatile Task current;           // tile being computed, for /status
    private final AtomicLong tilesComputed = new AtomicLong();
    private final AtomicLong computeNanos = new AtomicLong();
    private final long startMillis = System.currentTimeMillis();

    private Worker(String id, String masterHost) {
        this.id = id;
        this.masterHost = masterHost;
    }

    private void runForever() throws InterruptedException {
        startHeartbeats();
        while (true) {
            master = lookup(masterHost);
            try {
                work(master);
            } catch (IOException e) {   // RMI or TCP failure: master gone, or it declared us dead
                master = null;
                current = null;
                SyslogLogger.warn("Lost contact with master (" + SyslogLogger.rootCause(e) + "); waiting for it");
            }
        }
    }

    private void work(MasterService m) throws IOException, InterruptedException {
        m.registerWorker(id, InetAddress.getLocalHost().getHostName());
        SyslogLogger.info("Registered with master at " + masterHost + " (pid " + ProcessHandle.current().pid() + ")");
        while (true) {
            Task t = m.requestTask(id);
            if (t == null) { Thread.sleep(500); continue; }   // no work right now (e.g. between jobs)
            current = t;
            long start = System.nanoTime();
            short[] iters = compute(t);
            long nanos = System.nanoTime() - start;
            sendResult(t, iters);
            current = null;
            tilesComputed.incrementAndGet();
            computeNanos.addAndGet(nanos);
            SyslogLogger.info(String.format("Finished %s in %d ms", t, nanos / 1_000_000));
        }
    }

    private void startHeartbeats() {
        Thread hb = new Thread(() -> {
            while (true) {
                MasterService m = master;
                if (m != null) {
                    try {
                        m.heartbeat(id);
                    } catch (RemoteException e) {
                        SyslogLogger.warn("Heartbeat failed: " + SyslogLogger.rootCause(e));
                    }
                }
                try { Thread.sleep(HEARTBEAT_INTERVAL_MS); } catch (InterruptedException e) { return; }
            }
        }, "heartbeat");
        hb.setDaemon(true);   // must not keep the JVM alive on its own
        hb.start();
    }

    /** Raw iteration counts, row-major. The master applies the colors. */
    public static short[] compute(Task t) {
        Fractal f = Fractals.byName(t.fractal, t.juliaRe, t.juliaIm, t.degree);
        short[] out = new short[t.w * t.h];
        for (int j = 0; j < t.h; j++) {
            double im = t.im(t.y + j);
            for (int i = 0; i < t.w; i++) {
                out[j * t.w + i] = (short) f.iterations(t.re(t.x + i), im, t.maxIter);
            }
        }
        return out;
    }

    /** Header (jobId, tileId, width, height, length) then the shorts, big-endian. */
    private void sendResult(Task t, short[] iters) throws IOException {
        ByteBuffer payload = ByteBuffer.allocate(iters.length * 2);
        payload.asShortBuffer().put(iters);
        try (Socket s = Net.connect(masterHost, MasterService.RESULT_TCP_PORT);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            for (int v : new int[]{t.jobId, t.tileId, t.w, t.h, iters.length}) out.writeInt(v);
            out.write(payload.array());
            out.flush();
        }
    }

    /** Waits until the master's registry answers (it may start later, or be restarted). */
    private static MasterService lookup(String host) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return (MasterService) LocateRegistry.getRegistry(host, MasterService.RMI_REGISTRY_PORT)
                        .lookup(MasterService.NAME);
            } catch (RemoteException | NotBoundException e) {
                if (attempt == 1 || attempt % 15 == 0) {   // log about every 30 s, not every try
                    SyslogLogger.info("Waiting for master at " + host + " (attempt " + attempt + "): "
                            + SyslogLogger.rootCause(e));
                }
                Thread.sleep(2000);
            }
        }
    }

    private Map<String, Object> status() {
        Task t = current;
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("node", id);
        s.put("role", "WORKER");
        s.put("master", masterHost);
        s.put("connected", master != null);
        s.put("currentTile", t == null ? null : t.toString());
        s.put("tilesComputed", tilesComputed.get());
        s.put("uptimeSeconds", (System.currentTimeMillis() - startMillis) / 1000);
        return s;
    }

    private String metrics() {
        return "# HELP hydragrid_node_info Node identity and role.\n# TYPE hydragrid_node_info gauge\n"
                + "hydragrid_node_info{node=\"" + id + "\",role=\"worker\"} 1\n"
                + "# HELP hydragrid_worker_connected 1 while the worker is registered with a master.\n"
                + "# TYPE hydragrid_worker_connected gauge\n"
                + "hydragrid_worker_connected " + (master != null ? 1 : 0) + "\n"
                + "# HELP hydragrid_worker_tiles_computed_total Tiles computed and uploaded.\n"
                + "# TYPE hydragrid_worker_tiles_computed_total counter\n"
                + "hydragrid_worker_tiles_computed_total " + tilesComputed.get() + "\n"
                + "# HELP hydragrid_worker_compute_seconds_total Time spent computing tiles.\n"
                + "# TYPE hydragrid_worker_compute_seconds_total counter\n"
                + "hydragrid_worker_compute_seconds_total " + computeNanos.get() / 1e9 + "\n";
    }

    public static void main(String[] args) throws Exception {
        Properties cfg = Args.parse(args, Set.of("id", "master", "httpPort", "data"));
        if (!cfg.containsKey("id")) throw new IllegalArgumentException("--id is required, e.g. --id worker1");
        String id = NodeIdentity.validate(cfg.getProperty("id"));
        SyslogLogger.setSource(id);
        // A recreated master container gets a new IP: don't let the JVM cache DNS answers for long.
        Security.setProperty("networkaddress.cache.ttl", "5");
        Security.setProperty("networkaddress.cache.negative.ttl", "0");
        Net.installRmiTimeouts(Net.RMI_RESPONSE_TIMEOUT_MS);   // before the first RMI call
        try {
            if (cfg.containsKey("data")) NodeIdentity.bind(Path.of(cfg.getProperty("data")), id);
            Worker w = new Worker(id, cfg.getProperty("master", "localhost"));
            int httpPort = StatusServer.parsePort(cfg.getProperty("httpPort", "8081"));
            if (httpPort >= 0) new StatusServer(httpPort, w::status, w::metrics);
            w.runForever();
        } catch (RuntimeException | IOException e) {
            SyslogLogger.die("Worker failed", e);
        }
    }
}
