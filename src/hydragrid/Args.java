package hydragrid;

import java.util.Properties;

/** Parses "--key value" pairs on top of a set of defaults. Unknown keys are an error. */
public final class Args {
    private Args() {}

    public static Properties parse(String[] args, Properties defaults) {
        Properties p = new Properties();
        p.putAll(defaults);
        for (int i = 0; i < args.length; i += 2) {
            String key = args[i];
            if (!key.startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("Expected '--key value' pairs, got: " + key);
            }
            key = key.substring(2);
            if (!defaults.containsKey(key)) {
                throw new IllegalArgumentException("Unknown option --" + key + " (known: " + defaults.keySet() + ")");
            }
            p.setProperty(key, args[i + 1]);
        }
        return p;
    }
}
