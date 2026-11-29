package hydragrid.worker;

import hydragrid.Args;
import hydragrid.Log;
import hydragrid.MasterService;
import hydragrid.Task;
import hydragrid.fractal.Fractal;
import hydragrid.fractal.Mandelbrot;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.util.Properties;

/**
 * A worker ("head"): registers with the master over RMI, then loops
 * requestTask -> compute -> upload the result over TCP (pull model).
 * The worker connects to the master's TCP listener, so it needs no server socket itself.
 */
public final class Worker {
    private final String id;
    private final String masterHost;
    private final MasterService master;

    private Worker(String id, String masterHost, MasterService master) {
        this.id = id;
        this.masterHost = masterHost;
        this.master = master;
    }

    private void run() throws Exception {
        master.registerWorker(id, InetAddress.getLocalHost().getHostName());
        Log.info("Registered with master at " + masterHost);
        while (true) {
            Task t = master.requestTask(id);
            if (t == null) {          // no work right now; ask again shortly
                Thread.sleep(500);
                continue;
            }
            long start = System.nanoTime();
            short[] iters = compute(t);
            sendResult(t, iters);
            Log.info(String.format("Finished %s in %d ms", t, (System.nanoTime() - start) / 1_000_000));
        }
    }

    /** Raw iteration counts, row-major. The master applies the colors. */
    static short[] compute(Task t) {
        Fractal f = fractalFor(t.fractal);
        short[] out = new short[t.w * t.h];
        for (int j = 0; j < t.h; j++) {
            double im = t.im(t.y + j);
            for (int i = 0; i < t.w; i++) {
                out[j * t.w + i] = (short) f.iterations(t.re(t.x + i), im, t.maxIter);
            }
        }
        return out;
    }

    private static Fractal fractalFor(String name) {
        if (name.equals("mandelbrot")) return new Mandelbrot();
        throw new IllegalArgumentException("Unknown fractal '" + name + "' (available: mandelbrot)");
    }

    /** Header (jobId, tileId, width, height, length) then the shorts, big-endian. */
    private void sendResult(Task t, short[] iters) throws IOException {
        ByteBuffer payload = ByteBuffer.allocate(iters.length * 2);
        payload.asShortBuffer().put(iters);
        try (Socket s = new Socket(masterHost, MasterService.RESULT_TCP_PORT);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            out.writeInt(t.jobId);
            out.writeInt(t.tileId);
            out.writeInt(t.w);
            out.writeInt(t.h);
            out.writeInt(iters.length);
            out.write(payload.array());
            out.flush();
        }
    }

    /** The master may start after us (e.g. in Docker), so retry the lookup for a while. */
    private static MasterService lookup(String host) throws InterruptedException {
        for (int attempt = 1; attempt <= 30; attempt++) {
            try {
                return (MasterService) LocateRegistry.getRegistry(host, MasterService.RMI_REGISTRY_PORT)
                        .lookup(MasterService.NAME);
            } catch (RemoteException | NotBoundException e) {
                Log.info("Master not reachable yet (attempt " + attempt + "/30): " + e.getMessage());
                Thread.sleep(1000);
            }
        }
        throw new IllegalStateException("Could not reach master at " + host + ":"
                + MasterService.RMI_REGISTRY_PORT + " after 30 attempts");
    }

    public static void main(String[] args) throws Exception {
        Properties defaults = new Properties();
        defaults.setProperty("id", "");
        defaults.setProperty("master", "localhost");
        Properties cfg = Args.parse(args, defaults);
        String id = cfg.getProperty("id");
        if (id.isEmpty()) throw new IllegalArgumentException("--id is required, e.g. --id worker1");
        Log.setSource(id);

        String host = cfg.getProperty("master");
        Worker w = new Worker(id, host, lookup(host));
        try {
            w.run();
        } catch (RemoteException e) {
            Log.error("Lost contact with master (" + e.getMessage() + "), shutting down");
            System.exit(1);
        }
    }
}
