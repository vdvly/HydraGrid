package hydragrid;

import hydragrid.master.JobConfig;
import hydragrid.test.Check;
import hydragrid.test.LocalCluster;
import hydragrid.test.Test;
import hydragrid.tools.VerifyImage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/**
 * End-to-end: a real master and 3 real workers (separate JVMs, RMI + TCP on localhost) render
 * presets; every PNG must be pixel-identical to the single-process reference.
 */
public final class DistributedRenderTest {
    /** Compares each output PNG with the reference render of the same preset and size options. */
    static void checkIdentical(LocalCluster c, List<String> presets, Properties size) throws Exception {
        for (String preset : presets) {
            Properties s = JobConfig.jobs(preset, Path.of("presets.properties"), size).get(0).settings();
            BufferedImage actual = ImageIO.read(c.outDir().resolve(preset + ".png").toFile());
            Check.isTrue(actual != null, "missing output " + preset + ".png");
            Check.equal(0L, VerifyImage.mismatches(VerifyImage.reference(s), actual), "pixels differing in " + preset);
        }
    }

    static Properties size(String... kv) {
        Properties p = new Properties();
        for (int i = 0; i < kv.length; i += 2) p.setProperty(kv[i], kv[i + 1]);
        return p;
    }

    @Test(timeoutSeconds = 180)
    public void allEightPresetsDynamicModeArePixelIdentical() throws Exception {
        try (LocalCluster c = new LocalCluster()) {
            c.startMaster("--workers", "3", "--preset", String.join(",", GoldenTest.PRESETS),
                    "--width", "640", "--height", "480", "--tileSize", "64");
            for (int i = 1; i <= 3; i++) c.startWorker("worker" + i);
            Check.equal(0, c.waitForMasterExit(150), "master exit code");
            c.waitForLog("master", "Job 8 finished: multibrot3", 1);
            checkIdentical(c, GoldenTest.PRESETS, size("width", "640", "height", "480", "tileSize", "64"));
        }
    }

    @Test(timeoutSeconds = 180)
    public void staticModeIsPixelIdentical() throws Exception {
        List<String> presets = List.of("burning-ship-detail", "julia-dust");
        try (LocalCluster c = new LocalCluster()) {
            c.startMaster("--workers", "3", "--mode", "static", "--preset", String.join(",", presets),
                    "--width", "640", "--height", "480", "--tileSize", "64");
            for (int i = 1; i <= 3; i++) c.startWorker("worker" + i);
            Check.equal(0, c.waitForMasterExit(150), "master exit code");
            c.waitForLog("master", "Job 1 started: burning-ship-detail .* static mode", 1);
            checkIdentical(c, presets, size("width", "640", "height", "480", "tileSize", "64", "mode", "static"));
        }
    }
}
