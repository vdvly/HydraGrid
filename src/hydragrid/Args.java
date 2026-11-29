package hydragrid;

import java.util.Properties;
import java.util.Set;

/** Parses "--key value" pairs. Returns only the keys given on the command line; unknown keys are an error. */
public final class Args {
    private Args() {}

    public static Properties parse(String[] args, Set<String> knownKeys) {
        Properties p = new Properties();
        for (int i = 0; i < args.length; i += 2) {
            String key = args[i];
            if (!key.startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("Expected '--key value' pairs, got: " + key);
            }
            key = key.substring(2);
            if (!knownKeys.contains(key)) {
                throw new IllegalArgumentException("Unknown option --" + key + " (known: " + knownKeys + ")");
            }
            p.setProperty(key, args[i + 1]);
        }
        return p;
    }
}
