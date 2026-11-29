package hydragrid.master;

/**
 * Turns raw iteration counts into RGB colors. Applied only on the master,
 * so an image can be recolored without recomputing anything.
 */
public final class Palette {
    private final int[] lut;   // precomputed color for every iteration count < maxIter
    private final int maxIter;

    private Palette(int[] lut, int maxIter) {
        this.lut = lut;
        this.maxIter = maxIter;
    }

    public static Palette byName(String name, int maxIter) {
        if (name.equals("fire")) {
            return fire(maxIter);
        }
        throw new IllegalArgumentException("Unknown palette '" + name + "' (available: fire)");
    }

    /** Black -> red -> yellow -> white. */
    static Palette fire(int maxIter) {
        int[] lut = new int[maxIter];
        for (int i = 0; i < maxIter; i++) {
            double t = shade(i, maxIter);
            int r = channel(t * 3);
            int g = channel(t * 3 - 1);
            int b = channel(t * 3 - 2);
            lut[i] = (r << 16) | (g << 8) | b;
        }
        return new Palette(lut, maxIter);
    }

    /** RGB for an iteration count. Points that never escaped (inside the set) are black. */
    public int color(int iter) {
        return iter >= maxIter ? 0x000000 : lut[iter];
    }

    /**
     * Maps an iteration count to [0,1) on a log scale. Most pixels escape after very few
     * iterations, so a linear scale would leave the picture almost entirely dark.
     */
    private static double shade(int iter, int maxIter) {
        return Math.log1p(iter) / Math.log1p(maxIter);
    }

    private static int channel(double v) {
        return (int) Math.round(255 * Math.max(0, Math.min(1, v)));
    }
}
