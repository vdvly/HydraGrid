package hydragrid.master;

import hydragrid.SyslogLogger;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * TCP listener for tile results. One connection = one tile:
 *   int jobId, int tileId, int width, int height, int length, then length shorts (big-endian).
 */
final class ResultReceiver implements Runnable {
    private static final int MAX_TILE_PIXELS = 4096 * 4096;  // sanity limit for a corrupt header
    /** An upload that stalls this long is dropped, so a vanished worker cannot hold a thread forever. */
    static final int READ_TIMEOUT_MS = 30_000;

    private final ServerSocket server;
    private final MasterServer master;
    private final int readTimeoutMs;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    ResultReceiver(int port, MasterServer master, int readTimeoutMs) throws IOException {
        this.server = new ServerSocket(port);
        this.master = master;
        this.readTimeoutMs = readTimeoutMs;
    }

    int port() { return server.getLocalPort(); }

    @Override
    public void run() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                pool.submit(() -> handle(socket));
            } catch (IOException e) {
                if (!server.isClosed()) SyslogLogger.error("Result listener accept failed: " + e);
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(readTimeoutMs);
        } catch (IOException e) {
            SyslogLogger.error("Could not set a read timeout on " + socket + ": " + e);
        }
        try (socket; DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
            int jobId = in.readInt(), tileId = in.readInt();
            int w = in.readInt(), h = in.readInt(), len = in.readInt();
            if (w <= 0 || h <= 0 || len != w * h || len > MAX_TILE_PIXELS) {
                throw new IOException("bad header: tile " + tileId + " " + w + "x" + h + " len=" + len);
            }
            byte[] raw = new byte[len * 2];
            in.readFully(raw);
            short[] iters = new short[len];
            ByteBuffer.wrap(raw).asShortBuffer().get(iters);
            master.onResult(jobId, tileId, w, h, iters);
        } catch (IOException e) {
            master.onResultDropped();
            SyslogLogger.error("Dropped a tile result from " + socket.getRemoteSocketAddress() + ": " + e);
        }
    }

    void close() throws IOException {
        server.close();
        pool.shutdownNow();
    }
}
