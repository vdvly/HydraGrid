package hydragrid.master;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;

/**
 * Builds the settings of each job. Precedence: built-in defaults < preset < command line.
 * Presets live in presets.properties as "<preset>.<key>=<value>".
 */
public final class JobConfig {
    /** Keys that describe one render (allowed in presets and on the command line). */
    public static final Properties DEFAULTS = new Properties();
    static {
        DEFAULTS.setProperty("width", "1600");
        DEFAULTS.setProperty("height", "1200");
        DEFAULTS.setProperty("tileSize", "100");
        DEFAULTS.setProperty("maxIter", "1000");
        DEFAULTS.setProperty("fractal", "mandelbrot");
        DEFAULTS.setProperty("juliaC", "-0.8,0.156");
        DEFAULTS.setProperty("multibrotDegree", "3");
        DEFAULTS.setProperty("palette", "fire");
        DEFAULTS.setProperty("centerX", "-0.75");
        DEFAULTS.setProperty("centerY", "0");
        DEFAULTS.setProperty("zoom", "1");
        DEFAULTS.setProperty("mode", "dynamic");   // dynamic (pull) | static (pre-split)
    }

    private JobConfig() {}

    /** One job: an output name plus its full settings. */
    public record Spec(String name, Properties settings) {}

    /** The jobs to run, in order. */
    public static List<Spec> jobs(String presetList, Path presetFile, Properties cli) throws IOException {
        List<Spec> jobs = new ArrayList<>();
        if (presetList.isEmpty()) {   // no preset: a single job from defaults + command line
            Properties p = merged(new Properties(), cli);
            jobs.add(new Spec(p.getProperty("fractal"), p));
            return jobs;
        }
        Properties all = new Properties();
        try (Reader r = Files.newBufferedReader(presetFile)) {
            all.load(r);
        }
        for (String name : presetList.split(",")) {
            name = name.trim();
            Properties preset = new Properties();
            for (String key : all.stringPropertyNames()) {
                if (!key.startsWith(name + ".")) continue;
                String sub = key.substring(name.length() + 1);
                if (!DEFAULTS.containsKey(sub)) {
                    throw new IllegalArgumentException("Unknown key '" + key + "' in " + presetFile);
                }
                preset.setProperty(sub, all.getProperty(key));
            }
            if (preset.isEmpty()) {
                throw new IllegalArgumentException("Unknown preset '" + name + "' (available: " + presetNames(all) + ")");
            }
            jobs.add(new Spec(name, merged(preset, cli)));
        }
        return jobs;
    }

    private static Properties merged(Properties preset, Properties cli) {
        Properties p = new Properties();
        p.putAll(DEFAULTS);
        p.putAll(preset);
        p.putAll(cli);
        return p;
    }

    private static TreeSet<String> presetNames(Properties all) {
        TreeSet<String> names = new TreeSet<>();
        for (String key : all.stringPropertyNames()) names.add(key.substring(0, key.indexOf('.')));
        return names;
    }
}
