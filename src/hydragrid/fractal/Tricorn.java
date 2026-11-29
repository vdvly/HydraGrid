package hydragrid.fractal;

/** z = conj(z)^2 + c, z0 = 0 (also called the Mandelbar set). */
public final class Tricorn implements Fractal {
    @Override
    public int iterations(double re, double im, int maxIter) {
        double zr = 0, zi = 0;
        int n = 0;
        while (n < maxIter && zr * zr + zi * zi <= 4.0) {
            double tmp = zr * zr - zi * zi + re;
            zi = -2 * zr * zi + im;   // conjugation flips the sign of the cross term
            zr = tmp;
            n++;
        }
        return n;
    }
}
