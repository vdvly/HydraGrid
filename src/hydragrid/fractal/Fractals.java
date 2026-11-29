package hydragrid.fractal;

/** Factory: fractal name (as it travels in a Task) -> implementation. */
public final class Fractals {
    public static final String NAMES = "mandelbrot, julia, burning-ship, tricorn, multibrot";

    private Fractals() {}

    public static Fractal byName(String name, double juliaRe, double juliaIm, int degree) {
        return switch (name) {
            case "mandelbrot" -> new Mandelbrot();
            case "julia" -> new Julia(juliaRe, juliaIm);
            case "burning-ship" -> new BurningShip();
            case "tricorn" -> new Tricorn();
            case "multibrot" -> new Multibrot(degree);
            default -> throw new IllegalArgumentException("Unknown fractal '" + name + "' (available: " + NAMES + ")");
        };
    }
}
