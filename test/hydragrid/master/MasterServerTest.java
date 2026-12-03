package hydragrid.master;

import hydragrid.Task;
import hydragrid.test.Check;
import hydragrid.test.Test;
import hydragrid.worker.Worker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** MasterServer scheduling logic called directly (no RMI): registration and restarts. */
public final class MasterServerTest {
    /** Starts runJob in the background for a 2-tile job and returns the thread. */
    private static Thread runTwoTileJob(MasterServer master, Throwable[] error) throws Exception {
        Properties cli = new Properties();
        cli.setProperty("width", "200");
        cli.setProperty("height", "100");
        cli.setProperty("tileSize", "100");
        JobConfig.Spec spec = JobConfig.jobs("julia-classic", Path.of("presets.properties"), cli).get(0);
        Thread t = new Thread(() -> {
            try {
                master.runJob(1, spec);
            } catch (Throwable e) {
                error[0] = e;
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** Next task for the worker, waiting up to 2 s (runJob publishes the job asynchronously); null if none. */
    private static Task nextTask(MasterServer master, String worker) throws Exception {
        for (int i = 0; i < 100; i++) {
            Task t = master.requestTask(worker);
            if (t != null) return t;
            Thread.sleep(20);
        }
        return null;
    }

    /**
     * A worker process that restarts faster than the 6 s heartbeat timeout registers again under the
     * same id. The tile its previous process was computing is lost and must be handed out again,
     * otherwise the job can never finish.
     */
    @Test(timeoutSeconds = 30)
    public void workerRestartedWithinHeartbeatTimeoutGetsItsLostTileBack() throws Exception {
        MasterServer master = new MasterServer(Files.createTempDirectory("hydragrid-ms-"));
        master.registerWorker("w1", "host1");
        Throwable[] error = new Throwable[1];
        Thread job = runTwoTileJob(master, error);

        Task lost = nextTask(master, "w1");    // the old w1 process takes a tile, then crashes
        master.registerWorker("w1", "host1");  // the new w1 process registers 1 s later

        for (int i = 0; i < 2 && job.isAlive(); i++) {   // the new process computes whatever it is given
            Task t = nextTask(master, "w1");
            if (t == null) break;
            master.onResult(t.jobId, t.tileId, t.w, t.h, Worker.compute(t));
        }
        job.join(5000);
        Check.isTrue(!job.isAlive(), "job still waiting for tile " + lost.tileId + " that no worker is computing");
        Check.equal(null, error[0], "runJob error");
    }
}
