package hydragrid.fractal;

/** An escape-time fractal: how many iterations before the point (re, im) escapes. */
public interface Fractal {
    int iterations(double re, double im, int maxIter);
}
