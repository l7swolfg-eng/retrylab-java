package dev.retrylab.cli;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Checks flag syntax and scenario-specific options before the root builds domain objects. */
public final class SimulationCli {
    private static final Set<String> FLAGS = Set.of(
            "--clients", "--scenario", "--out", "--rate", "--duration-ms",
            "--outage-start-ms", "--outage-end-ms", "--capacity", "--runs",
            "--max-attempts", "--initial-delay-ms", "--max-delay-ms", "--processing-ms",
            "--seed", "--retry-after-seconds", "--strategies", "--budget", "--budget-capacity",
            "--breaker");

    private SimulationCli() {
    }

    /**
     * Checks flag names, duplicates and scenario-specific combinations.
     * @param args flag and value pairs after the simulate subcommand
     * @return an immutable snapshot of the supplied flags
     * @throws IllegalArgumentException if a flag is incomplete, repeated, unknown or incompatible
     */
    public static Map<String, String> parse(String[] args) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            String flag = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + flag);
            }
            if (values.putIfAbsent(flag, args[i + 1]) != null) {
                throw new IllegalArgumentException("Duplicate flag " + flag);
            }
            if (!FLAGS.contains(flag)) {
                throw new IllegalArgumentException("Unknown flag " + flag);
            }
        }
        validateScenario(values);
        return Map.copyOf(values);
    }

    private static void validateScenario(Map<String, String> values) {
        if (!values.containsKey("--budget") && values.containsKey("--budget-capacity")) {
            throw new IllegalArgumentException("--budget-capacity requires --budget");
        }
        String scenario = values.getOrDefault("--scenario", "burst");
        switch (scenario) {
            case "burst" -> {
                if (values.containsKey("--rate") || values.containsKey("--duration-ms")
                        || values.containsKey("--outage-start-ms") || values.containsKey("--outage-end-ms")) {
                    throw new IllegalArgumentException("Outage timing flags require --scenario outage");
                }
            }
            case "outage" -> {
                if (values.containsKey("--clients")) {
                    throw new IllegalArgumentException("--clients is burst-only; use --rate and --duration-ms");
                }
            }
            default -> throw new IllegalArgumentException("Unknown scenario: " + scenario);
        }
    }

    /**
     * Resolves the requested report location before the simulation starts.
     * @param flags validated flag and value pairs
     * @return the user path or null when export is disabled
     * @throws IllegalArgumentException if the supplied path is blank or invalid
     */
    public static Path outputDirectory(Map<String, String> flags) {
        String value = flags.get("--out");
        if (value == null) {
            return null;
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("--out requires a directory path");
        }
        return Path.of(value);
    }

    /**
     * Lists the accepted simulation flags and their units.
     * @param err diagnostic stream
     */
    public static void printUsage(PrintStream err) {
        err.println("Usage: RetryComparison simulate [--scenario burst|outage] [--capacity C]");
        err.println("       [--clients N (burst only)]");
        err.println("       [--rate N --duration-ms D --outage-start-ms A --outage-end-ms B (outage only)]");
        err.println("       [--strategies fixed,exponential,jitter] [--seed N] [--runs N]");
        err.println("       [--max-attempts N] [--initial-delay-ms N] [--max-delay-ms N]");
        err.println("       [--processing-ms N] [--retry-after-seconds N]");
        err.println("       [--budget ratio [--budget-capacity N]]");
        err.println("       [--breaker failureRatePercent,window,cooldownMs] [--out directory]");
    }
}
