package hydragrid.fractal;

/** z = z^2 + c with a fixed c, z0 = the pixel. */
public final class Julia implements Fractal {
    private final double cr, ci;

    public Julia(double cr, double ci) { this.cr = cr; this.ci = ci; }

    @Override
    public int iterations(double re, double im, int maxIter) {
        double zr = re, zi = im;
        int n = 0;
        while (n < maxIter && zr * zr + zi * zi <= 4.0) {
            double tmp = zr * zr - zi * zi + cr;
            zi = 2 * zr * zi + ci;
            zr = tmp;
            n++;
        }
        return n;
    }
}
