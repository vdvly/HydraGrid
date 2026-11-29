package hydragrid.master;

import hydragrid.Task;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/** One render: its tiles, the work queue, and the image being assembled. */
final class Job {
    final int id;
    final String name;
    final BufferedImage image;
    final Task[] tiles;
    final BlockingQueue<Task> pending = new LinkedBlockingQueue<>();
    final Map<Integer, String> assignedTo = new ConcurrentHashMap<>();  // tileId -> workerId
    final CountDownLatch finished = new CountDownLatch(1);
    final long startNanos = System.nanoTime();

    private final Palette palette;
    private final Set<Integer> accepted = ConcurrentHashMap.newKeySet();
    private final AtomicInteger painted = new AtomicInteger();

    Job(int id, String name, Properties cfg) {
        this.id = id;
        this.name = name;
        int width = intOf(cfg, "width");
        int height = intOf(cfg, "height");
        int tileSize = intOf(cfg, "tileSize");
        int maxIter = intOf(cfg, "maxIter");
        if (maxIter < 1 || maxIter > Short.MAX_VALUE) {
            // Results travel as 16-bit shorts, so iteration counts must fit in one.
            throw new IllegalArgumentException("maxIter must be between 1 and 32767, got " + maxIter);
        }
        if (width < 1 || height < 1 || tileSize < 1) {
            throw new IllegalArgumentException("width, height and tileSize must be positive");
        }
        double cx = Double.parseDouble(cfg.getProperty("centerX"));
        double cy = Double.parseDouble(cfg.getProperty("centerY"));
        double zoom = Double.parseDouble(cfg.getProperty("zoom"));
        String fractal = cfg.getProperty("fractal");

        this.palette = Palette.byName(cfg.getProperty("palette"), maxIter);
        this.image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);

        // Split the image row by row into tiles; edge tiles may be smaller.
        int cols = (width + tileSize - 1) / tileSize;
        int rows = (height + tileSize - 1) / tileSize;
        this.tiles = new Task[cols * rows];
        int tileId = 0;
        for (int ty = 0; ty < rows; ty++) {
            for (int tx = 0; tx < cols; tx++) {
                int x = tx * tileSize, y = ty * tileSize;
                int w = Math.min(tileSize, width - x), h = Math.min(tileSize, height - y);
                tiles[tileId] = new Task(id, tileId, x, y, w, h, width, height, cx, cy, zoom, maxIter, fractal);
                tileId++;
            }
        }
        pending.addAll(Arrays.asList(tiles));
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
        if (painted.incrementAndGet() == tiles.length) {
            finished.countDown();
        }
        return true;
    }

    int doneCount() {
        return painted.get();
    }

    private static int intOf(Properties cfg, String key) {
        return Integer.parseInt(cfg.getProperty(key));
    }
}
