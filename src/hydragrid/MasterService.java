package hydragrid;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * The master's RMI interface. Workers use it for control messages only;
 * the (large) tile results travel over a plain TCP socket instead.
 */
public interface MasterService extends Remote {
    String NAME = "MasterService";
    int RMI_REGISTRY_PORT = 1099;
    int RMI_OBJECT_PORT = 1100;   // fixed so it can be exposed between Docker containers
    int RESULT_TCP_PORT = 5000;   // workers connect here to upload tile results

    void registerWorker(String workerId, String host) throws RemoteException;

    void heartbeat(String workerId) throws RemoteException;

    /** Next tile to compute, or null if there is no work right now. */
    Task requestTask(String workerId) throws RemoteException;
}
