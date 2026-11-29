package hydragrid.worker;

import hydragrid.Args;
import hydragrid.MasterService;
import hydragrid.SyslogLogger;
import hydragrid.Task;
import hydragrid.fractal.Fractal;
import hydragrid.fractal.Fractals;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.RMISocketFactory;
import java.security.Security;
import java.util.Properties;
import java.util.Set;

/**
 * A worker ("head"): registers with the master over RMI, then loops
 * requestTask -> compute -> upload the result over TCP (pull model).
 * The worker connects to the master's TCP listener, so it needs no server socket itself.
 * A separate thread sends a heartbeat every 2 s, even while a tile is being computed.
 * If the master goes away (or declares this worker dead), the worker waits and registers again.
 */
public final class Worker {
    private static final long HEARTBEAT_INTERVAL_MS = 2_000;
    private static final int CONNECT_TIMEOUT_MS = 3_000;

    private final String id;
    private final String masterHost;
    private volatile MasterService master;   // null while disconnected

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
            long start = System.nanoTime();
            short[] iters = compute(t);
            sendResult(t, iters);
            SyslogLogger.info(String.format("Finished %s in %d ms", t, (System.nanoTime() - start) / 1_000_000));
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
    static short[] compute(Task t) {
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
        try (Socket s = connect(masterHost, MasterService.RESULT_TCP_PORT);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            for (int v : new int[]{t.jobId, t.tileId, t.w, t.h, iters.length}) out.writeInt(v);
            out.write(payload.array());
            out.flush();
        }
    }

    /**
     * TCP connect with a timeout. Without one, connecting to an IP that vanished (e.g. a recreated
     * master container) blocks for ~2 minutes of SYN retries. Also used for all RMI connections.
     */
    private static Socket connect(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        return s;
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

    public static void main(String[] args) throws Exception {
        Properties cfg = Args.parse(args, Set.of("id", "master"));
        String id = cfg.getProperty("id", "");
        if (id.isEmpty()) throw new IllegalArgumentException("--id is required, e.g. --id worker1");
        SyslogLogger.setSource(id);
        // A recreated master container gets a new IP: don't let the JVM cache DNS answers for long.
        Security.setProperty("networkaddress.cache.ttl", "5");
        Security.setProperty("networkaddress.cache.negative.ttl", "0");
        RMISocketFactory.setSocketFactory(new RMISocketFactory() {   // RMI client sockets get the timeout too
            public Socket createSocket(String host, int port) throws IOException { return connect(host, port); }
            public ServerSocket createServerSocket(int port) throws IOException { return new ServerSocket(port); }
        });
        try {
            new Worker(id, cfg.getProperty("master", "localhost")).runForever();
        } catch (RuntimeException e) {
            SyslogLogger.die("Worker failed", e);
        }
    }
}
