package hydragrid;

import java.io.Serializable;

/**
 * Everything a worker needs to compute one tile. Returned by MasterService.requestTask().
 * The descriptor is self-contained, so a worker can serve any job without restarting.
 */
public final class Task implements Serializable {
    private static final long serialVersionUID = 1L;

    public final int jobId, tileId;
    public final int x, y, w, h;      // pixel rectangle of this tile inside the full image
    public final int imgW, imgH;      // full image size
    public final double centerX, centerY, zoom;
    public final int maxIter;
    public final String fractal;
    public final double juliaRe, juliaIm;   // only used by "julia"
    public final int degree;                // only used by "multibrot"

    public Task(int jobId, int tileId, int x, int y, int w, int h, int imgW, int imgH,
                double centerX, double centerY, double zoom, int maxIter, String fractal,
                double juliaRe, double juliaIm, int degree) {
        this.jobId = jobId; this.tileId = tileId;
        this.x = x; this.y = y; this.w = w; this.h = h; this.imgW = imgW; this.imgH = imgH;
        this.centerX = centerX; this.centerY = centerY; this.zoom = zoom;
        this.maxIter = maxIter; this.fractal = fractal;
        this.juliaRe = juliaRe; this.juliaIm = juliaIm; this.degree = degree;
    }

    /** Size of one pixel in the complex plane. At zoom 1 the shorter image side spans 3 units. */
    public double pixelSize() {
        return 3.0 / (zoom * Math.min(imgW, imgH));
    }

    /** Real part for image column px (pixel centers, hence the +0.5). */
    public double re(int px) {
        return centerX + (px + 0.5 - imgW / 2.0) * pixelSize();
    }

    /** Imaginary part for image row py (rows grow downwards, the imaginary axis grows upwards). */
    public double im(int py) {
        return centerY - (py + 0.5 - imgH / 2.0) * pixelSize();
    }

    @Override
    public String toString() {
        return "job " + jobId + " tile " + tileId + " [" + x + "," + y + " " + w + "x" + h + "]";
    }
}
