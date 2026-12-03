package hydragrid.tools;

import hydragrid.Args;
import hydragrid.Task;
import hydragrid.fractal.Fractal;
import hydragrid.fractal.Fractals;
import hydragrid.master.JobConfig;
import hydragrid.master.Palette;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Checks a PNG made by the cluster against a single-process reference render of the same settings.
 * The reference uses only the fractal formulas, the palette and Task's pixel mapping: no tiles,
 * no RMI, no TCP. Identical images prove the distributed path loses or alters nothing.
 *
 *   java -cp out hydragrid.tools.VerifyImage --png output/julia-classic.png --preset julia-classic
 *   (any job option can follow, e.g. --width 6000 --height 6000 --maxIter 8000)
 * Exit code 0 = identical, 1 = different (or bad arguments).
 */
public final class VerifyImage {
    private VerifyImage() {}

    /** Renders the full image in this process, one row per parallel task (each pixel is independent). */
    public static BufferedImage reference(Properties s) {
        int width = Integer.parseInt(s.getProperty("width")), height = Integer.parseInt(s.getProperty("height"));
        int maxIter = Integer.parseInt(s.getProperty("maxIter"));
        int degree = Integer.parseInt(s.getProperty("multibrotDegree"));
        String[] c = s.getProperty("juliaC").split(",");
        double juliaRe = Double.parseDouble(c[0].trim()), juliaIm = Double.parseDouble(c[1].trim());
        String name = s.getProperty("fractal");
        Task whole = new Task(0, 0, 0, 0, width, height, width, height,
                Double.parseDouble(s.getProperty("centerX")), Double.parseDouble(s.getProperty("centerY")),
                Double.parseDouble(s.getProperty("zoom")), maxIter, name, juliaRe, juliaIm, degree);
        Fractal f = Fractals.byName(name, juliaRe, juliaIm, degree);
        Palette palette = Palette.byName(s.getProperty("palette"), maxIter);

        int[] rgb = new int[width * height];
        IntStream.range(0, height).parallel().forEach(y -> {
            double im = whole.im(y);
            for (int x = 0; x < width; x++) {
                rgb[y * width + x] = palette.color(f.iterations(whole.re(x), im, maxIter));
            }
        });
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, width, height, rgb, 0, width);
        return img;
    }

    /** Number of pixels whose RGB differs; -1 if the sizes differ. */
    public static long mismatches(BufferedImage a, BufferedImage b) {
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return -1;
        int w = a.getWidth(), h = a.getHeight();
        int[] ra = a.getRGB(0, 0, w, h, null, 0, w), rb = b.getRGB(0, 0, w, h, null, 0, w);
        long diff = 0;
        for (int i = 0; i < ra.length; i++) {
            if ((ra[i] & 0xffffff) != (rb[i] & 0xffffff)) diff++;
        }
        return diff;
    }

    public static void main(String[] args) throws IOException {
        Set<String> known = new HashSet<>(JobConfig.DEFAULTS.stringPropertyNames());
        known.addAll(Set.of("png", "preset", "presets"));
        Properties cli = Args.parse(args, known);
        String png = (String) cli.remove("png");
        if (png == null) throw new IllegalArgumentException("--png <file> is required");
        String preset = (String) cli.remove("preset");
        Path presetFile = Path.of((String) cli.getOrDefault("presets", "presets.properties"));
        cli.remove("presets");
        if (preset != null && preset.contains(",")) throw new IllegalArgumentException("--preset takes one name here");
        List<JobConfig.Spec> jobs = JobConfig.jobs(preset == null ? "" : preset, presetFile, cli);

        BufferedImage actual = ImageIO.read(Path.of(png).toFile());
        if (actual == null) throw new IOException("Not a readable PNG: " + png);
        long diff = mismatches(reference(jobs.get(0).settings()), actual);
        if (diff == 0) {
            System.out.println("IDENTICAL: " + png + " matches the single-process reference ("
                    + actual.getWidth() + "x" + actual.getHeight() + ")");
        } else {
            System.out.println("DIFFERENT: " + png + (diff < 0 ? " has the wrong size" : ": " + diff + " pixels differ"));
            System.exit(1);
        }
    }
}
