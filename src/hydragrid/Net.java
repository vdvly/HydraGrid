package hydragrid;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMISocketFactory;

/**
 * Network timeouts for every client connection. Without them, a peer that disappears without closing
 * its sockets (crashed host, network partition: packets are dropped, not refused) blocks a caller for
 * minutes, until TCP gives up retransmitting.
 */
public final class Net {
    public static final int CONNECT_TIMEOUT_MS = 3_000;
    /** Longest an RMI call may wait for its reply. Our remote methods all answer in milliseconds. */
    public static final int RMI_RESPONSE_TIMEOUT_MS = 10_000;

    private Net() {}

    /** TCP connect with a timeout (a vanished IP otherwise blocks for ~2 minutes of SYN retries). */
    public static Socket connect(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
        return s;
    }

    /**
     * Gives every RMI call made by this JVM a connect timeout and a reply timeout. Must run before
     * the first RMI call: the JDK reads the sun.rmi.* properties once.
     */
    public static void installRmiTimeouts(int responseTimeoutMs) throws IOException {
        System.setProperty("sun.rmi.transport.tcp.responseTimeout", String.valueOf(responseTimeoutMs));
        System.setProperty("sun.rmi.transport.tcp.handshakeTimeout", String.valueOf(CONNECT_TIMEOUT_MS));
        RMISocketFactory.setSocketFactory(new RMISocketFactory() {
            @Override
            public Socket createSocket(String host, int port) throws IOException { return connect(host, port); }

            @Override
            public ServerSocket createServerSocket(int port) throws IOException { return new ServerSocket(port); }
        });
    }
}
