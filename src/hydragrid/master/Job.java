package hydragrid.master;

import hydragrid.SyslogLogger;
import hydragrid.Task;
import hydragrid.fractal.Fractals;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** One render: its tiles, the work queues, and the image being assembled. */
final class Job {
    final int id;
    final String name;
    final String mode;
    final BufferedImage image;
    final Task[] tiles;
    final CountDownLatch finished = new CountDownLatch(1);
    final long startNanos = System.nanoTime();

    /** Shared queue: all tiles in dynamic mode, only reassigned tiles in static mode. */
    private final BlockingQueue<Task> pending = new LinkedBlockingQueue<>();
    /** Static mode only: each worker's pre-assigned share of the tiles. */
    private final Map<String, BlockingQueue<Task>> ownQueues = new ConcurrentHashMap<>();
    private final Map<Integer, String> assignedTo = new ConcurrentHashMap<>();   // tileId -> workerId
    private final Map<String, AtomicInteger> tilesPerWorker = new ConcurrentHashMap<>();
    private final Set<Integer> accepted = ConcurrentHashMap.newKeySet();
    private final AtomicInteger painted = new AtomicInteger();
    private final Palette palette;

    Job(int id, String name, Properties cfg, List<String> liveWorkers) {
        this.id = id;
        this.name = name;
        this.mode = cfg.getProperty("mode");
        int width = intOf(cfg, "width"), height = intOf(cfg, "height");
        int tileSize = intOf(cfg, "tileSize"), maxIter = intOf(cfg, "maxIter");
        int degree = intOf(cfg, "multibrotDegree");
        if (maxIter < 1 || maxIter > Short.MAX_VALUE) {
            // Results travel as 16-bit shorts, so iteration counts must fit in one.
            throw new IllegalArgumentException("maxIter must be between 1 and 32767, got " + maxIter);
        }
        if (width < 1 || height < 1 || tileSize < 1) {
            throw new IllegalArgumentException("width, height and tileSize must be positive");
        }
        if (!mode.equals("dynamic") && !mode.equals("static")) {
            throw new IllegalArgumentException("mode must be 'dynamic' or 'static', got '" + mode + "'");
        }
        String[] c = cfg.getProperty("juliaC").split(",");   // "re,im"
        double juliaRe = Double.parseDouble(c[0].trim()), juliaIm = Double.parseDouble(c[1].trim());
        double cx = Double.parseDouble(cfg.getProperty("centerX"));
        double cy = Double.parseDouble(cfg.getProperty("centerY"));
        double zoom = Double.parseDouble(cfg.getProperty("zoom"));
        String fractal = cfg.getProperty("fractal");
        Fractals.byName(fractal, juliaRe, juliaIm, degree);   // fail here, not on every worker

        this.palette = Palette.byName(cfg.getProperty("palette"), maxIter);
        this.image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);

        // Split the image row by row into tiles; edge tiles may be smaller.
        int cols = (width + tileSize - 1) / tileSize, rows = (height + tileSize - 1) / tileSize;
        this.tiles = new Task[cols * rows];
        for (int i = 0; i < tiles.length; i++) {
            int x = (i % cols) * tileSize, y = (i / cols) * tileSize;
            tiles[i] = new Task(id, i, x, y, Math.min(tileSize, width - x), Math.min(tileSize, height - y),
                    width, height, cx, cy, zoom, maxIter, fractal, juliaRe, juliaIm, degree);
        }

        if (mode.equals("static") && !liveWorkers.isEmpty()) {
            // Worker k gets the k-th contiguous block of tiles (a horizontal band of the image).
            int n = liveWorkers.size();
            for (int k = 0; k < n; k++) {
                int from = k * tiles.length / n, to = (k + 1) * tiles.length / n;
                ownQueues.put(liveWorkers.get(k), new LinkedBlockingQueue<>(Arrays.asList(tiles).subList(from, to)));
            }
        } else {
            pending.addAll(Arrays.asList(tiles));
        }
    }

    /** Next tile for this worker (its own static share first, then the shared queue), or null. */
    Task next(String workerId) {
        BlockingQueue<Task> own = ownQueues.get(workerId);
        Task t = own != null ? own.poll() : null;
        if (t == null) t = pending.poll();
        if (t != null) assignedTo.put(t.tileId, workerId);
        return t;
    }

    /**
     * A worker died or restarted: put its unfinished tiles (in progress or not yet started) back in
     * the shared queue. Returns the number of in-progress tiles requeued.
     */
    int reassignFrom(String workerId) {
        BlockingQueue<Task> own = ownQueues.remove(workerId);
        if (own != null && !own.isEmpty()) {
            SyslogLogger.warn("Reassigning " + own.size() + " not-yet-started static tiles of " + workerId);
            own.drainTo(pending);
        }
        int requeued = 0;
        for (Task t : tiles) {
            if (!accepted.contains(t.tileId) && assignedTo.remove(t.tileId, workerId)) {
                pending.add(t);
                requeued++;
                SyslogLogger.warn("Task reassigned: " + t + " (was on " + workerId + ", which died or restarted)");
            }
        }
        return requeued;
    }

    /**
     * Paints one tile result. Returns false, painting nothing, if the tile is unknown,
     * has the wrong size, or was already received (duplicate / late result).
     */
    boolean accept(int tileId, int w, int h, short[] iters) {
        if (tileId < 0 || tileId >= tiles.length) return false;
        Task t = tiles[tileId];
        if (t.w != w || t.h != h) return false;
        if (!accepted.add(tileId)) return false;   // atomic: only the first copy wins

        int[] rgb = new int[w * h];
        for (int i = 0; i < rgb.length; i++) {
            rgb[i] = palette.color(iters[i]);
        }
        image.setRGB(t.x, t.y, w, h, rgb, 0, w);   // tiles never overlap, so no lock needed
        tilesPerWorker.computeIfAbsent(workerOf(tileId), k -> new AtomicInteger()).incrementAndGet();
        if (painted.incrementAndGet() == tiles.length) {
            finished.countDown();
        }
        return true;
    }

    String workerOf(int tileId) { return assignedTo.getOrDefault(tileId, "?"); }
    int doneCount() { return painted.get(); }
    /** e.g. {worker1=60, worker2=65, worker3=67}, to show how the load was spread. */
    String tilesPerWorker() { return new TreeMap<>(tilesPerWorker).toString(); }

    private static int intOf(Properties cfg, String key) { return Integer.parseInt(cfg.getProperty(key)); }
}
