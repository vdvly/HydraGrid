package hydragrid.node;

import hydragrid.test.Check;
import hydragrid.test.Test;

import java.nio.file.Files;
import java.nio.file.Path;

public final class NodeIdentityTest {
    @Test
    public void firstStartWritesTheIdAndLaterStartsAcceptIt() throws Exception {
        Path data = Files.createTempDirectory("hydragrid-id-").resolve("node-a");
        NodeIdentity.bind(data, "node-a");
        Check.equal("node-a\n", Files.readString(data.resolve("node.id")), "node.id content");
        NodeIdentity.bind(data, "node-a");   // restart: same id, accepted
        Check.isTrue(!Files.exists(data.resolve("node.id.tmp")), "no temp file left behind");
    }

    @Test
    public void aVolumeOfAnotherNodeIsRefused() throws Exception {
        Path data = Files.createTempDirectory("hydragrid-id-");
        NodeIdentity.bind(data, "node-a");
        IllegalStateException e = Check.throwsType(IllegalStateException.class,
                () -> NodeIdentity.bind(data, "node-b"), "node-b starting on node-a's data");
        Check.isTrue(e.getMessage().contains("belongs to node 'node-a'"), "message: " + e.getMessage());
    }

    @Test
    public void invalidIdsAreRejected() {
        for (String bad : new String[]{"", "-x", "a b", "a/b", "../etc", "x".repeat(65)}) {
            Check.throwsType(IllegalArgumentException.class, () -> NodeIdentity.validate(bad), "id '" + bad + "'");
        }
        Check.equal("worker1", NodeIdentity.validate("worker1"), "valid id");
        Check.equal("hydra-master.a_1", NodeIdentity.validate("hydra-master.a_1"), "valid id");
    }
}
