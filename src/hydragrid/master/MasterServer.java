package hydragrid.master;

import hydragrid.Args;
import hydragrid.Log;
import hydragrid.MasterService;
import hydragrid.Task;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** The master: hands out tiles over RMI, receives results over TCP, writes PNGs. */
public final class MasterServer implements MasterService {
    private static final String BANNER = String.join("\n",
            "  ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~",
            "     H Y D R A G R I D    ::    master node",
            "     Cut off a head, and the grid grows it back.",
            "  ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~");

    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();  // workerId -> millis
    private final Path outDir;
    private volatile Job job;   // the job currently being rendered (null between jobs)
    private Registry registry;
    private ResultReceiver receiver;

    MasterServer(Path outDir) {
        this.outDir = outDir;
    }

    // ---------------------------------------------------------------- RMI methods

    @Override
    public void registerWorker(String workerId, String host) {
        boolean known = lastSeen.put(workerId, System.currentTimeMillis()) != null;
        Log.info((known ? "Worker re-registered: " : "New head joined the grid: ") + workerId + " @ " + host
                + " (" + lastSeen.size() + " registered)");
    }

    @Override
    public void heartbeat(String workerId) throws RemoteException {
        requireKnown(workerId);
        lastSeen.put(workerId, System.currentTimeMillis());
    }

    @Override
    public Task requestTask(String workerId) throws RemoteException {
        requireKnown(workerId);
        lastSeen.put(workerId, System.currentTimeMillis());
        Job j = job;
        if (j == null) return null;
        Task t = j.pending.poll();
        if (t != null) {
            j.assignedTo.put(t.tileId, workerId);
            Log.info("Assigned " + t + " to " + workerId);
        }
        return t;
    }

    private void requireKnown(String workerId) throws RemoteException {
        if (!lastSeen.containsKey(workerId)) {
            throw new RemoteException("Unknown worker '" + workerId + "': call registerWorker first");
        }
    }

    // ---------------------------------------------------------------- results (called by ResultReceiver)

    void onResult(int jobId, int tileId, int w, int h, short[] iters) {
        Job j = job;
        if (j == null || j.id != jobId) {
            Log.info("Ignored late result for old job " + jobId + " tile " + tileId);
            return;
        }
        if (!j.accept(tileId, w, h, iters)) {
            Log.info("Ignored duplicate/invalid result for job " + jobId + " tile " + tileId);
            return;
        }
        Log.info("Tile " + tileId + " done by " + j.assignedTo.get(tileId)
                + " (" + j.doneCount() + "/" + j.tiles.length + ")");
    }

    // ---------------------------------------------------------------- lifecycle

    void start() throws IOException {
        registry = LocateRegistry.createRegistry(RMI_REGISTRY_PORT);
        MasterService stub = (MasterService) UnicastRemoteObject.exportObject(this, RMI_OBJECT_PORT);
        registry.rebind(NAME, stub);
        receiver = new ResultReceiver(RESULT_TCP_PORT, this);
        new Thread(receiver, "result-receiver").start();
        Log.info("RMI registry on :" + RMI_REGISTRY_PORT + ", MasterService on :" + RMI_OBJECT_PORT
                + ", tile results on TCP :" + RESULT_TCP_PORT);
    }

    void waitForWorkers(int wanted) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (lastSeen.size() < wanted) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Only " + lastSeen.size() + " of " + wanted
                        + " workers registered within 60 s");
            }
            Log.info("Waiting for heads: " + lastSeen.size() + "/" + wanted + " registered");
            Thread.sleep(1000);
        }
    }

    void runJob(String name, Properties cfg) throws Exception {
        Job j = new Job(1, name, cfg);
        Log.info("Job " + j.id + " started: " + name + " " + j.image.getWidth() + "x" + j.image.getHeight()
                + ", " + j.tiles.length + " tiles, maxIter " + cfg.getProperty("maxIter"));
        job = j;   // from now on requestTask() hands out this job's tiles

        // Save a partial PNG about every second so progress can be watched in a browser.
        Path partial = outDir.resolve("partial.png");
        while (!j.finished.await(1, TimeUnit.SECONDS)) {
            savePng(j.image, partial);
        }

        double seconds = (System.nanoTime() - j.startNanos) / 1e9;
        Path out = outDir.resolve(name + ".png");
        savePng(j.image, out);
        savePng(j.image, partial);
        Log.info(String.format("Job %d finished: %s in %.2f s -> %s", j.id, name, seconds, out));
        job = null;
    }

    void shutdown() throws Exception {
        receiver.close();
        registry.unbind(NAME);
        UnicastRemoteObject.unexportObject(this, true);
        UnicastRemoteObject.unexportObject(registry, true);
    }

    /** Writes to a temp file first, then renames, so a reader never sees a half-written PNG. */
    private static void savePng(BufferedImage img, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        if (!ImageIO.write(img, "png", tmp.toFile())) {
            throw new IOException("No PNG writer available");
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }

    // ---------------------------------------------------------------- main

    public static void main(String[] args) throws Exception {
        System.out.println(BANNER);
        Log.setSource("master");

        Properties defaults = new Properties();
        defaults.setProperty("width", "1600");
        defaults.setProperty("height", "1200");
        defaults.setProperty("tileSize", "100");
        defaults.setProperty("maxIter", "1000");
        defaults.setProperty("fractal", "mandelbrot");
        defaults.setProperty("palette", "fire");
        defaults.setProperty("centerX", "-0.75");
        defaults.setProperty("centerY", "0");
        defaults.setProperty("zoom", "1");
        defaults.setProperty("workers", "1");      // wait for this many workers before starting
        defaults.setProperty("out", "output");
        Properties cfg = Args.parse(args, defaults);

        if (System.getProperty("java.rmi.server.hostname") == null) {
            Log.info("WARNING: -Djava.rmi.server.hostname is not set; remote workers may get an unreachable address");
        }

        MasterServer master = new MasterServer(Path.of(cfg.getProperty("out")));
        master.start();
        master.waitForWorkers(Integer.parseInt(cfg.getProperty("workers")));
        master.runJob(cfg.getProperty("fractal"), cfg);
        master.shutdown();
        Log.info("Master shutting down. Heads will notice and exit.");
        System.exit(0);   // RMI keeps non-daemon threads alive; exit explicitly
    }
}
