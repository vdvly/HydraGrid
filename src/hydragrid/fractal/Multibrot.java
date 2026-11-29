package hydragrid.fractal;

/** z = z^d + c, z0 = 0, for an integer degree d >= 2 (d = 2 is the Mandelbrot set). */
public final class Multibrot implements Fractal {
    private final int degree;

    public Multibrot(int degree) {
        if (degree < 2) throw new IllegalArgumentException("multibrotDegree must be >= 2, got " + degree);
        this.degree = degree;
    }

    @Override
    public int iterations(double re, double im, int maxIter) {
        double zr = 0, zi = 0;
        int n = 0;
        while (n < maxIter && zr * zr + zi * zi <= 4.0) {
            // z^d by repeated complex multiplication: (pr + i pi) * (zr + i zi)
            double pr = zr, pi = zi;
            for (int k = 1; k < degree; k++) {
                double tmp = pr * zr - pi * zi;
                pi = pr * zi + pi * zr;
                pr = tmp;
            }
            zr = pr + re;
            zi = pi + im;
            n++;
        }
        return n;
    }
}
