package hydragrid.fractal;

/** z = z^2 + c, z0 = 0, c = the pixel. Plain doubles, no complex-number class (speed). */
public final class Mandelbrot implements Fractal {
    @Override
    public int iterations(double re, double im, int maxIter) {
        double zr = 0, zi = 0;
        int n = 0;
        while (n < maxIter && zr * zr + zi * zi <= 4.0) {
            double tmp = zr * zr - zi * zi + re;
            zi = 2 * zr * zi + im;
            zr = tmp;
            n++;
        }
        return n;
    }
}
