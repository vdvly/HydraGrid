package hydragrid.master;

import hydragrid.Args;
import hydragrid.SyslogLogger;
import hydragrid.MasterService;
import hydragrid.Task;
import hydragrid.node.NodeIdentity;
import hydragrid.node.StatusServer;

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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** The master: hands out tiles over RMI, receives results over TCP, detects dead workers, writes PNGs. */
public final class MasterServer implements MasterService {
    private static final String BANNER = String.join("\n",
            "  ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~",
            "     H Y D R A G R I D    ::    master node",
            "     Cut off a head, and the grid grows it back.",
            "  ~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~");
    private static final long HEARTBEAT_TIMEOUT_MS = 6_000;

    private final Map<String, Long> lastSeen = new ConcurrentHashMap<>();  // live workers -> last contact (millis)
    private final Path outDir;
    private volatile Job job;   // the job currently being rendered (null between jobs)
    private Registry registry;
    private ResultReceiver receiver;
    private final long startMillis = System.currentTimeMillis();
    // Counters since start, exposed on /metrics.
    private final AtomicLong tilesAssigned = new AtomicLong(), tilesReassigned = new AtomicLong();
    private final AtomicLong resultsAccepted = new AtomicLong(), resultsIgnored = new AtomicLong();
    private final AtomicLong resultsDropped = new AtomicLong(), workersDeclaredDead = new AtomicLong();

    MasterServer(Path outDir) { this.outDir = outDir; }

    /**
     * A worker registers once per process start (or after it lost contact). If the id is still
     * known, the previous process came back before the heartbeat timeout: whatever it was computing
     * is lost, so its tiles go back to the queue, exactly as if it had been declared dead.
     */
    @Override
    public synchronized void registerWorker(String workerId, String host) {
        boolean known = lastSeen.put(workerId, System.currentTimeMillis()) != null;
        SyslogLogger.info((known ? "Worker re-registered: " : "New head joined the grid: ") + workerId + " @ " + host
                + " (" + lastSeen.size() + " live)");
        Job j = job;
        if (known && j != null) tilesReassigned.addAndGet(j.reassignFrom(workerId));
    }

    @Override
    public void heartbeat(String workerId) throws RemoteException { touch(workerId); }

    /** Synchronized with markDead() so a tile can never be handed to a worker that is being declared dead. */
    @Override
    public synchronized Task requestTask(String workerId) throws RemoteException {
        touch(workerId);
        Job j = job;
        if (j == null) return null;
        Task t = j.next(workerId);
        if (t != null) {
            tilesAssigned.incrementAndGet();
            SyslogLogger.info("Task assigned: " + t + " -> " + workerId);
        }
        return t;
    }

    /** Records contact from a live worker; a worker already declared dead must register again. */
    private void touch(String workerId) throws RemoteException {
        if (lastSeen.computeIfPresent(workerId, (k, v) -> System.currentTimeMillis()) == null) {
            throw new RemoteException("Unknown or dead worker '" + workerId + "': it must register again");
        }
    }

    /** Runs every second: any worker silent for more than 6 s is declared dead. */
    private void checkHeartbeats() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> e : lastSeen.entrySet()) {
            long silentMs = now - e.getValue();
            if (silentMs > HEARTBEAT_TIMEOUT_MS) markDead(e.getKey(), silentMs);
        }
    }

    private synchronized void markDead(String workerId, long silentMs) {
        if (lastSeen.remove(workerId) == null) return;
        workersDeclaredDead.incrementAndGet();
        SyslogLogger.warn(String.format("Heartbeat lost: %s silent for %.1f s", workerId, silentMs / 1000.0));
        SyslogLogger.warn("Worker DEAD: " + workerId + " (a head was cut off, " + lastSeen.size() + " live)");
        Job j = job;
        if (j != null) tilesReassigned.addAndGet(j.reassignFrom(workerId));
        if (lastSeen.isEmpty()) SyslogLogger.error("No live workers left; waiting for a head to grow back");
    }

    void onResult(int jobId, int tileId, int w, int h, short[] iters) {
        Job j = job;
        if (j == null || j.id != jobId) {
            resultsIgnored.incrementAndGet();
            SyslogLogger.info("Ignored late result for old job " + jobId + " tile " + tileId);
            return;
        }
        if (!j.accept(tileId, w, h, iters)) {
            resultsIgnored.incrementAndGet();
            SyslogLogger.info("Ignored duplicate/invalid result for job " + jobId + " tile " + tileId);
            return;
        }
        resultsAccepted.incrementAndGet();
        SyslogLogger.info("Task done: tile " + tileId + " by " + j.workerOf(tileId)
                + " (" + j.doneCount() + "/" + j.tiles.length + ")");
    }

    void start() throws IOException {
        registry = LocateRegistry.createRegistry(RMI_REGISTRY_PORT);
        MasterService stub = (MasterService) UnicastRemoteObject.exportObject(this, RMI_OBJECT_PORT);
        registry.rebind(NAME, stub);
        receiver = new ResultReceiver(RESULT_TCP_PORT, this, ResultReceiver.READ_TIMEOUT_MS);
        new Thread(receiver, "result-receiver").start();
        ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
        monitor.scheduleAtFixedRate(this::checkHeartbeats, 1, 1, TimeUnit.SECONDS);
        SyslogLogger.info("RMI registry on :" + RMI_REGISTRY_PORT + ", MasterService on :" + RMI_OBJECT_PORT
                + ", tile results on TCP :" + RESULT_TCP_PORT);
    }

    void waitForWorkers(int wanted) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (lastSeen.size() < wanted) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Only " + lastSeen.size() + " of " + wanted
                        + " workers registered within 60 s");
            }
            SyslogLogger.info("Waiting for heads: " + lastSeen.size() + "/" + wanted + " registered");
            Thread.sleep(1000);
        }
    }

    void runJob(int jobId, JobConfig.Spec spec) throws Exception {
        List<String> live = new ArrayList<>(lastSeen.keySet());
        live.sort(null);
        Job j = new Job(jobId, spec.name(), spec.settings(), live);
        Properties s = spec.settings();
        SyslogLogger.info(String.format("Job %d started: %s (%s) %dx%d, %d tiles, maxIter %s, %s mode, palette %s",
                j.id, j.name, s.getProperty("fractal"), j.image.getWidth(), j.image.getHeight(), j.tiles.length,
                s.getProperty("maxIter"), j.mode, s.getProperty("palette")));
        job = j;   // from now on requestTask() hands out this job's tiles

        // Save a partial PNG about every second so progress can be watched in a browser.
        Path partial = outDir.resolve("partial.png");
        while (!j.finished.await(1, TimeUnit.SECONDS)) {
            savePng(j.image, partial);
        }

        double seconds = (System.nanoTime() - j.startNanos) / 1e9;
        job = null;
        Path out = outDir.resolve(j.name + ".png");
        savePng(j.image, out);
        savePng(j.image, partial);
        SyslogLogger.info(String.format("Job %d finished: %s in %.2f s -> %s", j.id, j.name, seconds, out));
        SyslogLogger.info("Tiles per head: " + j.tilesPerWorker());
    }

    /** A tile upload that failed before it was complete (I/O error, timeout, bad header). */
    void onResultDropped() { resultsDropped.incrementAndGet(); }

    Map<String, Object> status() {
        long now = System.currentTimeMillis();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("node", "master");
        s.put("role", "MASTER");
        s.put("uptimeSeconds", (now - startMillis) / 1000);
        List<Map<String, Object>> workers = new ArrayList<>();
        new java.util.TreeMap<>(lastSeen).forEach((id, seen) -> workers.add(new LinkedHashMap<>(Map.<String, Object>of("id", id, "silentMs", now - seen))));
        s.put("workersLive", workers.size());
        s.put("workers", workers);
        Job j = job;
        if (j == null) {
            s.put("job", null);
        } else {
            Map<String, Object> js = new LinkedHashMap<>();
            js.put("id", j.id);
            js.put("name", j.name);
            js.put("mode", j.mode);
            js.put("tilesTotal", j.tiles.length);
            js.put("tilesDone", j.doneCount());
            js.put("elapsedSeconds", (System.nanoTime() - j.startNanos) / 1e9);
            s.put("job", js);
        }
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("tilesAssigned", tilesAssigned.get());
        c.put("tilesReassigned", tilesReassigned.get());
        c.put("resultsAccepted", resultsAccepted.get());
        c.put("resultsIgnored", resultsIgnored.get());
        c.put("resultsDropped", resultsDropped.get());
        c.put("workersDeclaredDead", workersDeclaredDead.get());
        s.put("counters", c);
        return s;
    }

    /** Prometheus text format. */
    String metrics() {
        Job j = job;
        StringBuilder m = new StringBuilder();
        metric(m, "hydragrid_node_info{node=\"master\",role=\"master\"}", "gauge", "Node identity and role.", 1);
        metric(m, "hydragrid_workers_live", "gauge", "Workers currently sending heartbeats.", lastSeen.size());
        metric(m, "hydragrid_job_running", "gauge", "1 while a job is being rendered.", j == null ? 0 : 1);
        metric(m, "hydragrid_job_tiles_total", "gauge", "Tiles in the current job.", j == null ? 0 : j.tiles.length);
        metric(m, "hydragrid_job_tiles_done", "gauge", "Tiles of the current job received.", j == null ? 0 : j.doneCount());
        metric(m, "hydragrid_tiles_assigned_total", "counter", "Tiles handed out to workers.", tilesAssigned.get());
        metric(m, "hydragrid_tiles_reassigned_total", "counter", "In-progress tiles requeued after a worker died or restarted.", tilesReassigned.get());
        metric(m, "hydragrid_results_accepted_total", "counter", "Tile results painted.", resultsAccepted.get());
        metric(m, "hydragrid_results_ignored_total", "counter", "Duplicate, late or invalid tile results.", resultsIgnored.get());
        metric(m, "hydragrid_results_dropped_total", "counter", "Tile uploads that failed or timed out.", resultsDropped.get());
        metric(m, "hydragrid_workers_declared_dead_total", "counter", "Workers declared dead by the heartbeat check.", workersDeclaredDead.get());
        return m.toString();
    }

    private static void metric(StringBuilder m, String series, String type, String help, long value) {
        String name = series.contains("{") ? series.substring(0, series.indexOf('{')) : series;
        m.append("# HELP ").append(name).append(' ').append(help).append('\n');
        m.append("# TYPE ").append(name).append(' ').append(type).append('\n');
        m.append(series).append(' ').append(value).append('\n');
    }

    void shutdown() throws Exception {
        receiver.close();
        registry.unbind(NAME);
        UnicastRemoteObject.unexportObject(this, true);
        UnicastRemoteObject.unexportObject(registry, true);
    }

    /**
     * Writes x.tmp.png first, then renames it over x.png in one atomic step, so a reader
     * (e.g. the live viewer) only ever sees the old or the new complete PNG, never a half-written one.
     */
    private static void savePng(BufferedImage img, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName().toString().replaceFirst("\\.png$", ".tmp.png"));
        if (!ImageIO.write(img, "png", tmp.toFile())) {
            throw new IOException("No PNG writer available");
        }
        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public static void main(String[] args) throws Exception {
        System.out.println(BANNER);
        SyslogLogger.setSource("master");

        // Job keys (width, fractal, ...) plus master-only keys.
        Set<String> known = new HashSet<>(JobConfig.DEFAULTS.stringPropertyNames());
        known.addAll(Set.of("preset", "presets", "workers", "out", "httpPort", "data"));
        Properties cli = Args.parse(args, known);
        String presetList = (String) cli.remove("preset");
        Path presetFile = Path.of((String) cli.getOrDefault("presets", "presets.properties"));
        int workers = Integer.parseInt((String) cli.getOrDefault("workers", "1"));   // wait for this many
        Path outDir = Path.of((String) cli.getOrDefault("out", "output"));
        int httpPort = StatusServer.parsePort((String) cli.getOrDefault("httpPort", "8081"));
        String dataDir = (String) cli.get("data");
        cli.keySet().removeAll(Set.of("presets", "workers", "out", "httpPort", "data"));
        List<JobConfig.Spec> jobs = JobConfig.jobs(presetList == null ? "" : presetList, presetFile, cli);

        if (System.getProperty("java.rmi.server.hostname") == null) {
            SyslogLogger.warn("-Djava.rmi.server.hostname is not set; remote workers may get an unreachable address");
        }

        MasterServer master = new MasterServer(outDir);
        try {
            if (dataDir != null) NodeIdentity.bind(Path.of(dataDir), "master");
            master.start();
            if (httpPort >= 0) new StatusServer(httpPort, master::status, master::metrics);
            master.waitForWorkers(workers);
            for (int i = 0; i < jobs.size(); i++) master.runJob(i + 1, jobs.get(i));
            SyslogLogger.info("All " + jobs.size() + " job(s) done. Master shutting down; heads will wait for the next master.");
            master.shutdown();
        } catch (Exception e) {
            SyslogLogger.die("Master failed", e);
        }
        System.exit(0);   // RMI keeps non-daemon threads alive; exit explicitly
    }
}
