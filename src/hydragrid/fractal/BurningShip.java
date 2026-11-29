package hydragrid.fractal;

/** z = (|Re z| + i|Im z|)^2 + c, z0 = 0. */
public final class BurningShip implements Fractal {
    @Override
    public int iterations(double re, double im, int maxIter) {
        im = -im;   // by convention the imaginary axis is flipped so the "ship" sails upright
        double zr = 0, zi = 0;
        int n = 0;
        while (n < maxIter && zr * zr + zi * zi <= 4.0) {
            double ar = Math.abs(zr), ai = Math.abs(zi);
            zr = ar * ar - ai * ai + re;
            zi = 2 * ar * ai + im;
            n++;
        }
        return n;
    }
}
