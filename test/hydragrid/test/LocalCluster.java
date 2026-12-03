package hydragrid.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starts a real master and real workers as separate JVMs on localhost (like run-local.sh), so the
 * integration tests go through actual RMI and TCP. Each process writes its output to a log file in
 * a temporary folder. Every process started here is killed when the test JVM exits.
 * Uses the fixed ports 1099, 1100 and 5000: nothing else may be using them.
 */
public final class LocalCluster implements AutoCloseable {
    public final Path dir;
    private final Map<String, Process> processes = new LinkedHashMap<>();
    private final List<Process> all = new ArrayList<>();

    public LocalCluster() throws IOException {
        dir = Files.createTempDirectory("hydragrid-test-");
        Runtime.getRuntime().addShutdownHook(new Thread(this::killAll));
    }

    public Path outDir() { return dir.resolve("output"); }

    public Process startMaster(String... args) throws IOException {
        List<String> cmd = javaCommand("-Djava.rmi.server.hostname=localhost", "hydragrid.master.MasterServer",
                "--out", outDir().toString(), "--httpPort", "0");
        cmd.addAll(List.of(args));
        return start("master", cmd);
    }

    public Process startWorker(String id) throws IOException {
        return start(id, javaCommand("hydragrid.worker.Worker", "--id", id, "--master", "localhost", "--httpPort", "0"));
    }

    /** Kills a process at once (like kill -9 / a crashed container). */
    public void kill(String name) throws InterruptedException {
        Process p = processes.get(name);
        p.destroyForcibly();
        p.waitFor();
    }

    public String log(String name) throws IOException {
        return Files.readString(dir.resolve(name + ".log"), StandardCharsets.UTF_8);
    }

    /** Waits until the process log contains a match for the regex; returns the match. */
    public Matcher waitForLog(String name, String regex, int seconds) throws IOException, InterruptedException {
        Pattern p = Pattern.compile(regex);
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Matcher m = p.matcher(log(name));
            if (m.find()) return m;
            Thread.sleep(100);
        }
        throw new AssertionError("'" + regex + "' not seen in " + name + ".log within " + seconds + " s. Log:\n" + tail(name));
    }

    /** Waits for the master to exit and returns its exit code. */
    public int waitForMasterExit(int seconds) throws InterruptedException, IOException {
        Process m = processes.get("master");
        if (!m.waitFor(seconds, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new AssertionError("master still running after " + seconds + " s. Log:\n" + tail("master"));
        }
        return m.exitValue();
    }

    /** GET on the status HTTP server of a process (its port is read from its log). */
    public String httpGet(String name, String path) throws Exception {
        String port = waitForLog(name, "Status HTTP on :(\\d+)", 10).group(1);
        java.net.http.HttpResponse<String> r = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + path)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new AssertionError("GET " + path + " on " + name + ": HTTP " + r.statusCode());
        return r.body();
    }

    public String tail(String name) throws IOException {
        String log = log(name);
        return log.length() <= 4000 ? log : "..." + log.substring(log.length() - 4000);
    }

    private Process start(String name, List<String> cmd) throws IOException {
        Process p = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(dir.resolve(name + ".log").toFile())
                .start();
        processes.put(name, p);
        all.add(p);
        return p;
    }

    private static List<String> javaCommand(String... args) {
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> cmd = new ArrayList<>(List.of(java, "-cp", System.getProperty("java.class.path")));
        cmd.addAll(List.of(args));
        return cmd;
    }

    private void killAll() {
        for (Process p : all) p.destroyForcibly();
    }

    @Override
    public void close() {
        killAll();
    }
}
