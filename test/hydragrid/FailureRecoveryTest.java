package hydragrid;

import hydragrid.test.Check;
import hydragrid.test.LocalCluster;
import hydragrid.test.Test;

import java.util.List;
import java.util.Properties;

/**
 * Real process failures during a render (master + 3 worker JVMs on localhost). The render is
 * burning-ship-detail at 4000x4000, maxIter 8000, in 400 px tiles: long enough (~10 s) that the
 * heartbeat timeout (6 s) expires before the end, and slow tiles (~0.2 s each) so a killed worker
 * is almost certainly in the middle of one.
 */
public final class FailureRecoveryTest {
    private static final String[] RENDER = {"--workers", "3", "--preset", "burning-ship-detail",
            "--width", "4000", "--height", "4000", "--maxIter", "8000", "--tileSize", "400"};
    private static final Properties SIZE = DistributedRenderTest.size(
            "width", "4000", "height", "4000", "maxIter", "8000", "tileSize", "400");

    private static LocalCluster startRender() throws Exception {
        LocalCluster c = new LocalCluster();
        c.startMaster(RENDER);
        for (int i = 1; i <= 3; i++) c.startWorker("worker" + i);
        c.waitForLog("master", "Job 1 started", 30);
        c.waitForLog("master", "Task done: tile \\d+ by worker2", 30);   // worker2 is busy
        return c;
    }

    @Test(timeoutSeconds = 240)
    public void killedWorkerIsDetectedAndItsTilesAreReassigned() throws Exception {
        try (LocalCluster c = startRender()) {
            c.kill("worker2");
            c.waitForLog("master", "Heartbeat lost: worker2 silent for", 30);
            c.waitForLog("master", "Worker DEAD: worker2", 5);
            // The status endpoints report the failure while the render goes on.
            String metrics = c.httpGet("master", "/metrics");
            Check.isTrue(metrics.contains("\nhydragrid_workers_live 2\n"), "2 live workers in:\n" + metrics);
            Check.isTrue(metrics.contains("\nhydragrid_workers_declared_dead_total 1\n"), "1 dead worker in:\n" + metrics);
            Check.isTrue(c.httpGet("worker1", "/status").contains("\"connected\":true"), "worker1 still connected");
            Check.equal(0, c.waitForMasterExit(120), "master exit code");
            System.out.println("    master: " + c.waitForLog("master", "Job 1 finished: .*", 1).group());
            DistributedRenderTest.checkIdentical(c, List.of("burning-ship-detail"), SIZE);
        }
    }

    /** A worker that comes back faster than the heartbeat timeout (like `docker restart`). */
    @Test(timeoutSeconds = 240)
    public void workerRestartedQuicklyDoesNotLoseItsTile() throws Exception {
        try (LocalCluster c = startRender()) {
            c.kill("worker2");
            c.startWorker("worker2");                       // same id, new process, ~1 s later
            c.waitForLog("master", "Worker re-registered: worker2", 30);
            Check.equal(0, c.waitForMasterExit(90), "master exit code (a lost tile makes the master wait forever)");
            DistributedRenderTest.checkIdentical(c, List.of("burning-ship-detail"), SIZE);
        }
    }
}
