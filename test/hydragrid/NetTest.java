package hydragrid;

import hydragrid.test.Check;
import hydragrid.test.Test;

import java.io.IOException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

/** The client timeouts of Net: an RMI call or a TCP connect can never block for minutes. */
public final class NetTest {
    /** A remote method that never answers in time, like a master behind a network partition. */
    public interface Hanging extends Remote {
        void hang() throws RemoteException;
    }

    static final class HangingImpl implements Hanging {
        @Override
        public void hang() {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test(timeoutSeconds = 30)
    public void rmiCallWithoutReplyFailsAfterTheResponseTimeout() throws Exception {
        Net.installRmiTimeouts(1_500);   // the worker uses Net.RMI_RESPONSE_TIMEOUT_MS (10 s)
        Registry registry = LocateRegistry.createRegistry(18099);
        HangingImpl impl = new HangingImpl();
        registry.rebind("hanging", UnicastRemoteObject.exportObject(impl, 0));

        Hanging stub = (Hanging) LocateRegistry.getRegistry("localhost", 18099).lookup("hanging");
        long start = System.nanoTime();
        RemoteException e = Check.throwsType(RemoteException.class, stub::hang, "call to a server that never replies");
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("    failed after " + ms + " ms with: " + e);
        Check.isTrue(ms >= 1_400 && ms < 5_000, "expected to fail after ~1.5 s, took " + ms + " ms");

        UnicastRemoteObject.unexportObject(impl, true);
        UnicastRemoteObject.unexportObject(registry, true);
    }

    @Test(timeoutSeconds = 30)
    public void connectToUnreachableAddressFailsWithinTheConnectTimeout() {
        long start = System.nanoTime();
        // 10.255.255.1 is a private address that normally does not answer (packets are dropped).
        IOException e = Check.throwsType(IOException.class, () -> Net.connect("10.255.255.1", 5000), "connect");
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("    failed after " + ms + " ms with: " + e);
        Check.isTrue(ms < Net.CONNECT_TIMEOUT_MS + 1_000, "connect took " + ms + " ms");
    }
}
