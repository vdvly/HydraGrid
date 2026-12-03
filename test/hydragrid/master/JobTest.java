package hydragrid.master;

import hydragrid.Task;
import hydragrid.test.Check;
import hydragrid.test.Test;
import hydragrid.tools.VerifyImage;
import hydragrid.worker.Worker;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/** Scheduler tests on Job alone (no network): queues, static bands, reassignment, result checks. */
public final class JobTest {
    /** julia-classic at 333x217 with 50 px tiles: 7x5 = 35 tiles, the last column and row are smaller. */
    private static Properties settings(String mode) throws Exception {
        Properties cli = new Properties();
        cli.setProperty("width", "333");
        cli.setProperty("height", "217");
        cli.setProperty("tileSize", "50");
        cli.setProperty("mode", mode);
        return JobConfig.jobs("julia-classic", Path.of("presets.properties"), cli).get(0).settings();
    }

    private static boolean complete(Job job, Task t) {
        return job.accept(t.tileId, t.w, t.h, Worker.compute(t));
    }

    @Test
    public void dynamicModeAssemblesTheReferenceImage() throws Exception {
        Properties s = settings("dynamic");
        Job job = new Job(1, "t", s, List.of("w1", "w2"));
        Check.equal(35, job.tiles.length, "tile count");
        Set<Integer> seen = new HashSet<>();
        String[] workers = {"w1", "w2"};
        for (int i = 0; ; i++) {
            Task t = job.next(workers[i % 2]);
            if (t == null) break;
            Check.isTrue(seen.add(t.tileId), "tile " + t.tileId + " handed out twice");
            Check.isTrue(complete(job, t), "result for tile " + t.tileId + " accepted");
        }
        Check.equal(35, seen.size(), "every tile handed out once");
        Check.equal(0L, job.finished.getCount(), "job finished latch released");
        Check.equal(0L, VerifyImage.mismatches(VerifyImage.reference(s), job.image), "pixels different from reference");
    }

    @Test
    public void staticModeGivesEachWorkerItsOwnBand() throws Exception {
        Job job = new Job(1, "t", settings("static"), List.of("w1", "w2"));
        Check.equal(0, job.next("w1").tileId, "w1 starts at the top of its band");
        Check.equal(17, job.next("w2").tileId, "w2 starts at tile 35*1/2 = 17");
        Check.equal(null, job.next("w3"), "a worker without a band gets nothing while the shared queue is empty");
    }

    @Test
    public void deadWorkerTilesGoBackToTheSharedQueue() throws Exception {
        Properties s = settings("static");
        Job job = new Job(1, "t", s, List.of("w1", "w2"));
        Task inFlight = job.next("w1");        // w1 takes tile 0 and then dies
        job.reassignFrom("w1");                 // its in-flight tile and its untouched band are requeued
        int count = 0;
        for (Task t; (t = job.next("w2")) != null; count++) {
            Check.isTrue(complete(job, t), "result accepted for tile " + t.tileId);
        }
        Check.equal(35, count, "w2 computed every tile, including w1's");
        Check.equal("w2", job.workerOf(inFlight.tileId), "the dead worker's tile was redone by w2");
        Check.equal(0L, VerifyImage.mismatches(VerifyImage.reference(s), job.image), "pixels different from reference");
    }

    @Test
    public void duplicateLateAndMalformedResultsAreIgnored() throws Exception {
        Job job = new Job(1, "t", settings("dynamic"), List.of("w1"));
        Task t = job.next("w1");
        short[] data = Worker.compute(t);
        Check.isTrue(job.accept(t.tileId, t.w, t.h, data), "first copy accepted");
        Check.isTrue(!job.accept(t.tileId, t.w, t.h, data), "duplicate rejected");
        Check.isTrue(!job.accept(t.tileId, t.w + 1, t.h, data), "wrong size rejected");
        Check.isTrue(!job.accept(-1, t.w, t.h, data), "negative tile id rejected");
        Check.isTrue(!job.accept(35, t.w, t.h, data), "unknown tile id rejected");
        Check.equal(1, job.doneCount(), "only one tile counted");
    }

    @Test
    public void invalidSettingsFailWhenTheJobIsCreated() throws Exception {
        Properties tooDeep = settings("dynamic");
        tooDeep.setProperty("maxIter", "40000");
        Check.throwsType(IllegalArgumentException.class, () -> new Job(1, "t", tooDeep, List.of()), "maxIter > 32767");
        Properties badMode = settings("dynamic");
        badMode.setProperty("mode", "random");
        Check.throwsType(IllegalArgumentException.class, () -> new Job(1, "t", badMode, List.of()), "unknown mode");
        Properties badFractal = settings("dynamic");
        badFractal.setProperty("fractal", "koch");
        Check.throwsType(IllegalArgumentException.class, () -> new Job(1, "t", badFractal, List.of()), "unknown fractal");
    }
}
