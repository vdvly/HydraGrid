package hydragrid;

import hydragrid.fractal.Fractal;
import hydragrid.fractal.Fractals;
import hydragrid.master.JobConfig;
import hydragrid.master.Palette;
import hydragrid.test.Check;
import hydragrid.test.Test;
import hydragrid.tools.VerifyImage;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.CRC32;

/**
 * Golden-master regression tests: checksums of what the fractals, palettes and presets produce,
 * recorded from the v1 code (commit ad992cb). If one of these fails, an algorithm, a palette or a
 * preset changed its output. Print the current values with:
 *   java -cp "out;out-test" hydragrid.GoldenTest      (':' instead of ';' outside Windows)
 */
public final class GoldenTest {
    static final List<String> PRESETS = List.of("mandelbrot-full", "seahorse-valley", "elephant-valley",
            "julia-classic", "julia-dust", "burning-ship-detail", "tricorn", "multibrot3");

    static final Map<String, Long> FRACTAL_CRC = Map.of(
            "mandelbrot", 1013263735L, "julia", 2144657842L, "burning-ship", 2167447159L,
            "tricorn", 1455852704L, "multibrot", 4294600980L);
    static final Map<String, Long> PALETTE_CRC = Map.of(
            "grayscale", 1661443003L, "fire", 2302512846L, "ocean", 2269902328L, "rainbow", 2523876931L);
    static final Map<String, Long> PRESET_CRC = Map.of(
            "mandelbrot-full", 2857826416L, "seahorse-valley", 2508808990L, "elephant-valley", 384090554L,
            "julia-classic", 1422091874L, "julia-dust", 3966451422L, "burning-ship-detail", 3863650239L,
            "tricorn", 2275494484L, "multibrot3", 3010205471L);

    @Test
    public void knownIterationCounts() {
        Fractal m = Fractals.byName("mandelbrot", 0, 0, 2);
        Check.equal(500, m.iterations(0, 0, 500), "origin is inside the Mandelbrot set");
        Check.equal(1, m.iterations(2, 2, 500), "2+2i escapes after one step");
        Check.equal(500, m.iterations(-1, 0, 500), "-1 is a period-2 point, inside");
        Check.equal(m.iterations(-0.75, 0.1, 500), Fractals.byName("multibrot", 0, 0, 2).iterations(-0.75, 0.1, 500),
                "multibrot of degree 2 is the Mandelbrot set");
    }

    @Test
    public void fractalIterationsUnchanged() {
        for (String name : FRACTAL_CRC.keySet()) {
            Check.equal(FRACTAL_CRC.get(name), fractalCrc(name), "iteration checksum of " + name);
        }
    }

    @Test
    public void paletteColorsUnchanged() {
        for (String name : PALETTE_CRC.keySet()) {
            Check.equal(PALETTE_CRC.get(name), paletteCrc(name), "color checksum of palette " + name);
        }
    }

    @Test
    public void presetReferenceImagesUnchanged() throws Exception {
        for (String preset : PRESETS) {
            Check.equal(PRESET_CRC.get(preset), presetCrc(preset), "reference image checksum of preset " + preset);
        }
    }

    @Test
    public void unknownNamesAreRejected() {
        Check.throwsType(IllegalArgumentException.class, () -> Fractals.byName("koch", 0, 0, 2), "unknown fractal");
        Check.throwsType(IllegalArgumentException.class, () -> Palette.byName("neon", 100), "unknown palette");
        Check.throwsType(IllegalArgumentException.class, () -> Fractals.byName("multibrot", 0, 0, 1), "degree 1");
        Check.throwsType(IllegalArgumentException.class,
                () -> JobConfig.jobs("no-such-preset", Path.of("presets.properties"), new Properties()), "unknown preset");
    }

    /** Iteration counts on a 97x61 grid around an interesting region of each fractal. */
    static long fractalCrc(String name) {
        Fractal f = Fractals.byName(name, -0.8, 0.156, 3);
        CRC32 crc = new CRC32();
        ByteBuffer buf = ByteBuffer.allocate(4);
        for (int j = 0; j < 61; j++) {
            for (int i = 0; i < 97; i++) {
                double re = -2.1 + i * 3.0 / 96, im = -1.3 + j * 2.6 / 60;
                buf.clear();
                buf.putInt(f.iterations(re, im, 700));
                crc.update(buf.array());
            }
        }
        return crc.getValue();
    }

    /** Every color of the palette at maxIter 1000, plus the "inside" color. */
    static long paletteCrc(String name) {
        Palette p = Palette.byName(name, 1000);
        CRC32 crc = new CRC32();
        ByteBuffer buf = ByteBuffer.allocate(4);
        for (int iter = 0; iter <= 1000; iter++) {
            buf.clear();
            buf.putInt(p.color(iter));
            crc.update(buf.array());
        }
        return crc.getValue();
    }

    /** The single-process reference render of the preset at 320x240. */
    static long presetCrc(String preset) throws Exception {
        Properties size = new Properties();
        size.setProperty("width", "320");
        size.setProperty("height", "240");
        BufferedImage img = VerifyImage.reference(
                JobConfig.jobs(preset, Path.of("presets.properties"), size).get(0).settings());
        int[] rgb = img.getRGB(0, 0, 320, 240, null, 0, 320);
        CRC32 crc = new CRC32();
        ByteBuffer buf = ByteBuffer.allocate(rgb.length * 4);
        for (int v : rgb) buf.putInt(v & 0xffffff);
        crc.update(buf.array());
        return crc.getValue();
    }

    /** Prints the current checksums, to record new goldens after an intended change. */
    public static void main(String[] args) throws Exception {
        Map<String, Long> out = new TreeMap<>();
        for (String n : FRACTAL_CRC.keySet()) out.put("fractal " + n, fractalCrc(n));
        for (String n : PALETTE_CRC.keySet()) out.put("palette " + n, paletteCrc(n));
        for (String n : PRESETS) out.put("preset " + n, presetCrc(n));
        out.forEach((k, v) -> System.out.println(k + " = " + v + "L"));
    }
}
