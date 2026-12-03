package hydragrid.master;

import hydragrid.test.Check;
import hydragrid.test.Test;

import java.io.DataOutputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The TCP result listener: stalled uploads are dropped and cannot starve the 4 handler threads. */
public final class ResultReceiverTest {
    @SuppressWarnings("unchecked")
    private static long counter(MasterServer m, String name) {
        return (Long) ((Map<String, Object>) m.status().get("counters")).get(name);
    }

    @Test(timeoutSeconds = 30)
    public void stalledUploadsAreDroppedAndOthersStillGetThrough() throws Exception {
        MasterServer master = new MasterServer(Files.createTempDirectory("hydragrid-rr-"));
        ResultReceiver receiver = new ResultReceiver(0, master, 500);
        new Thread(receiver, "result-receiver").start();
        List<Socket> stalled = new ArrayList<>();
        try {
            // 4 uploads that send 3 bytes of the header and then go silent: all 4 handler threads busy.
            for (int i = 0; i < 4; i++) {
                Socket s = new Socket("localhost", receiver.port());
                OutputStream out = s.getOutputStream();
                out.write(new byte[]{0, 0, 0});
                out.flush();
                stalled.add(s);
            }
            // A 5th, complete upload (for a job that is not running, so it is ignored, not painted).
            try (Socket s = new Socket("localhost", receiver.port());
                 DataOutputStream out = new DataOutputStream(s.getOutputStream())) {
                for (int v : new int[]{7, 0, 2, 2, 4}) out.writeInt(v);
                for (int i = 0; i < 4; i++) out.writeShort(1);
            }
            long deadline = System.currentTimeMillis() + 5_000;
            while (counter(master, "resultsIgnored") == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50);
            Check.equal(4L, counter(master, "resultsDropped"), "stalled uploads dropped");
            Check.equal(1L, counter(master, "resultsIgnored"), "complete upload processed (and ignored: no job)");
        } finally {
            for (Socket s : stalled) s.close();
            receiver.close();
        }
    }
}
