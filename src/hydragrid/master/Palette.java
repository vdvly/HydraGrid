package hydragrid.master;

import java.awt.Color;

/**
 * Turns raw iteration counts into RGB colors. Applied only on the master,
 * so an image can be recolored without recomputing anything.
 */
public final class Palette {
    public static final String NAMES = "grayscale, fire, ocean, rainbow";

    private final int[] lut;   // precomputed color for every iteration count < maxIter
    private final int maxIter;

    private Palette(int[] lut, int maxIter) {
        this.lut = lut;
        this.maxIter = maxIter;
    }

    public static Palette byName(String name, int maxIter) {
        int[] lut = new int[maxIter];
        for (int i = 0; i < maxIter; i++) {
            double t = shade(i, maxIter);
            lut[i] = switch (name) {
                case "grayscale" -> ramp(t, 0x000000, 0xffffff);
                case "fire" -> ramp(t, 0x000000, 0xff0000, 0xffff00, 0xffffff);
                case "ocean" -> ramp(t, 0x000010, 0x003080, 0x00a0e0, 0xe0ffff);
                // HSB hue cycling: three full rainbows across the iteration range
                case "rainbow" -> Color.HSBtoRGB((float) (t * 3 % 1.0), 0.85f, 1.0f) & 0xffffff;
                default -> throw new IllegalArgumentException("Unknown palette '" + name + "' (available: " + NAMES + ")");
            };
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

    /** Linear gradient through evenly spaced color stops, t in [0,1]. */
    private static int ramp(double t, int... stops) {
        double pos = t * (stops.length - 1);
        int i = Math.min((int) pos, stops.length - 2);
        double f = pos - i;
        int a = stops[i], b = stops[i + 1];
        int r = mix(a >> 16, b >> 16, f), g = mix(a >> 8, b >> 8, f), bl = mix(a, b, f);
        return (r << 16) | (g << 8) | bl;
    }

    private static int mix(int a, int b, double f) {
        a &= 0xff;
        b &= 0xff;
        return (int) Math.round(a + (b - a) * f);
    }
}
