package hydragrid.node;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.regex.Pattern;

/**
 * Stable node identity. A node's id comes from its configuration (--id), never from its IP address.
 * With a data folder, the id is also written to <data>/node.id on first start, and every later start
 * checks it: a data folder (Docker volume) that belongs to another node is refused, so two nodes can
 * never share or swap persistent state by mistake.
 */
public final class NodeIdentity {
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private NodeIdentity() {}

    public static String validate(String id) {
        if (id == null || !VALID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid node id '" + id
                    + "': use 1-64 letters, digits, '.', '_' or '-', starting with a letter or digit");
        }
        return id;
    }

    /** Creates <dataDir>/node.id for this id, or checks that the existing one matches. */
    public static void bind(Path dataDir, String id) throws IOException {
        validate(id);
        Files.createDirectories(dataDir);
        Path file = dataDir.resolve("node.id");
        if (Files.exists(file)) {
            String owner = Files.readString(file, StandardCharsets.UTF_8).trim();
            if (!owner.equals(id)) {
                throw new IllegalStateException("Data folder " + dataDir + " belongs to node '" + owner
                        + "', not '" + id + "'. Refusing to start (wrong volume?)");
            }
            return;
        }
        // Write to a temp file, force it to disk, then rename: a crash never leaves a half-written id.
        Path tmp = dataDir.resolve("node.id.tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ch.write(java.nio.ByteBuffer.wrap((id + "\n").getBytes(StandardCharsets.UTF_8)));
            ch.force(true);
        }
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
    }
}
