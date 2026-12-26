package dev.retrylab;

import dev.retrylab.cli.SimulationCli;
import dev.retrylab.export.SimulationExport;
import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.retry.ExponentialBackoffStrategy;
import dev.retrylab.retry.ExponentialJitterStrategy;
import dev.retrylab.retry.FixedDelayStrategy;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.retry.RetryReport;
import dev.retrylab.retry.RetryStrategy;
import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.RetryLabServer;
import dev.retrylab.server.ServerMode;
import dev.retrylab.simulation.ArrivalSchedule;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.simulation.OutageScenario;
import dev.retrylab.time.Clock;
import dev.retrylab.time.Sleeper;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Wires the comparison and simulation commands to their policies, servers and reports. */
public final class RetryComparison {
    private RetryComparison() {
    }

    /**
     * Dispatches the selected experiment and exits with its status.
     * @param args command-line arguments in their original order
     */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /**
     * Processes a command without terminating the JVM.
     * @param args command-line arguments in their original order
     * @param out normal output stream
     * @param err diagnostic stream
     * @return zero on success, one on execution failure or two for invalid usage
     */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        boolean simulation = args.length > 0 && "simulate".equals(args[0]);
        try {
            if (simulation) {
                return runSimulation(Arrays.copyOfRange(args, 1, args.length), out, err);
            }
            try (HttpClient client = HttpClient.newHttpClient()) {
                RetryExecutor executor = new RetryExecutor(client, Clock.system(), Sleeper.system());
                return run(args, out, err, executor);
            }
        } catch (RuntimeException e) {
            err.println((simulation ? "Could not run simulation: " : "Could not run comparison: ") + e);
            return 1;
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err,
                   RetryExecutor executor) {
        if (args.length != 0 && args.length != 3 && args.length != 4) {
            printUsage(err);
            return 2;
        }

        int failures = 2;
        int maxAttempts = 3;
        long initialDelayMillis = 1000;
        long maxDelayMillis = RetryPolicy.DEFAULT_MAX_DELAY_MILLIS;

        RetryPolicy policy;
        try {
            if (args.length >= 3) {
                failures = Integer.parseInt(args[0]);
                maxAttempts = Integer.parseInt(args[1]);
                initialDelayMillis = Long.parseLong(args[2]);
            }
            if (args.length == 4) {
                maxDelayMillis = Long.parseLong(args[3]);
            }
            if (failures < 0 || initialDelayMillis < 0) {
                throw new IllegalArgumentException();
            }
            policy = new RetryPolicy(maxAttempts, maxDelayMillis);
        } catch (IllegalArgumentException e) {
            err.println("Invalid comparison arguments.");
            printUsage(err);
            return 2;
        }

        return compare(failures, initialDelayMillis, policy, executor, out, err);
    }

    private static int compare(int failures, long initialDelayMillis, RetryPolicy policy,
                               RetryExecutor executor, PrintStream out, PrintStream err) {
        int maxAttempts = policy.maxAttempts();
        long maxDelayMillis = policy.maxDelayMillis();
        out.println("RetryLab - Strategy Comparison");
        out.println("Simulated failures: " + failures);
        out.println("Maximum attempts: " + maxAttempts);
        out.println("Initial delay: " + initialDelayMillis + " ms");
        out.println("Maximum delay: " + maxDelayMillis + " ms");

        try {
            String[] names = {"None", "Fixed", "Exponential", "Exponential jitter"};
            RetryStrategy[] strategies = {
                    new FixedDelayStrategy(0),
                    new FixedDelayStrategy(initialDelayMillis),
                    new ExponentialBackoffStrategy(initialDelayMillis),
                    new ExponentialJitterStrategy(initialDelayMillis)
            };
            RetryExecutor.Result[] results = new RetryExecutor.Result[names.length];

            for (int i = 0; i < names.length; i++) {
                out.println("\n--- " + names[i] + " ---");
                RetryPolicy scenarioPolicy = i == 0
                        ? new RetryPolicy(1, maxDelayMillis)
                        : policy;
                results[i] = runScenario(executor, strategies[i], scenarioPolicy, failures);
                RetryReport.printHistory(results[i], out);
            }

            out.println("\n----- Comparison Results -----");
            out.printf("%-22s %-24s %-24s %-10s %s%n",
                    "Strategy", "Response", "Outcome", "Attempts", "Time (ms)");
            for (int i = 0; i < names.length; i++) {
                RetryExecutor.Result result = results[i];
                out.printf("%-22s %-24s %-24s %-10d %d%n",
                        names[i],
                        RetryReport.responseLabel(result.statusCode(), result.exception()),
                        result.outcome(), result.attempts(), result.elapsedMillis());
            }

            // Failed HTTP attempts are expected experimental results.
            return 0;
        } catch (IOException | RuntimeException e) {
            err.println("Could not run comparison: " + e);
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Comparison interrupted.");
            return 1;
        }
    }

    static RetryExecutor.Result runScenario(
            RetryExecutor executor,
            RetryStrategy strategy,
            RetryPolicy policy,
            int failuresBeforeSuccess
    ) throws IOException, InterruptedException {
        RetryLabServer server = new RetryLabServer(failuresBeforeSuccess, 0);
        server.start();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            return executor.execute(request, strategy, policy);
        } finally {
            server.stop();
        }
    }

    private static void printUsage(PrintStream err) {
        err.println("Usage: RetryComparison "
                + "[failuresBeforeSuccess maxAttempts initialDelayMillis [maxDelayMillis]]");
    }

    record Options(LoadSimulation.Config config, List<LoadSimulation.Strategy> strategies, Path outputDirectory) {
        Options {
            strategies = List.copyOf(strategies);
        }
    }

    private static int runSimulation(String[] args, PrintStream out, PrintStream err) {
        Options options;
        try {
            options = parseSimulation(args);
        } catch (IllegalArgumentException e) {
            err.println("Invalid simulation arguments: " + e.getMessage());
            SimulationCli.printUsage(err);
            return 2;
        }

        LoadSimulation.Config config = options.config();
        try {
            SimulationExport.printConfiguration(config, out);
            if (options.outputDirectory() != null) {
                Files.createDirectories(options.outputDirectory());
            }
            List<LoadSimulation.StrategySummary> results = LoadSimulation.compare(config, options.strategies());
            SimulationExport.printResults(results, out);
            if (options.outputDirectory() != null) {
                SimulationExport.write(options.outputDirectory(), config, results, args);
                out.println("Results written to " + options.outputDirectory());
            }
            return 0;
        } catch (IOException | RuntimeException e) {
            err.println("Could not run simulation: " + e);
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Simulation interrupted.");
            return 1;
        }
    }

    static Options parseSimulation(String[] args) {
        Map<String, String> flags = SimulationCli.parse(args);
        Path output = SimulationCli.outputDirectory(flags);
        CircuitBreaker.Config breaker = flags.containsKey("--breaker")
                ? parseBreaker(flags.get("--breaker")) : null;
        RetryBudget.Config budget = flags.containsKey("--budget")
                ? new RetryBudget.Config(Double.parseDouble(flags.get("--budget")),
                        integer(flags, "--budget-capacity", RetryBudget.DEFAULT_CAPACITY)) : null;
        OutageScenario outage = outageScenario(flags);
        int clients = outage == null ? integer(flags, "--clients", 200) : outage.schedule().clientCount();
        ServerMode.Capacity mode = new ServerMode.Capacity(integer(flags, "--capacity", 20),
                number(flags, "--processing-ms", 100), flags.containsKey("--retry-after-seconds")
                        ? Long.valueOf(flags.get("--retry-after-seconds")) : null);
        RetryPolicy policy = new RetryPolicy(integer(flags, "--max-attempts", 5),
                number(flags, "--max-delay-ms", RetryPolicy.DEFAULT_MAX_DELAY_MILLIS));
        LoadSimulation.Config config = new LoadSimulation.Config(clients, mode, policy,
                number(flags, "--initial-delay-ms", 100), number(flags, "--seed", 42),
                integer(flags, "--runs", 1), budget, breaker, outage);
        return new Options(config, parseStrategies(flags.getOrDefault("--strategies",
                "fixed,exponential,jitter")), output);
    }

    private static OutageScenario outageScenario(Map<String, String> flags) {
        if (!"outage".equals(flags.get("--scenario"))) {
            return null;
        }
        ArrivalSchedule schedule = new ArrivalSchedule(integer(flags, "--rate", 100),
                number(flags, "--duration-ms", 10_000));
        OutageWindow window = new OutageWindow(number(flags, "--outage-start-ms", 3_000),
                number(flags, "--outage-end-ms", 6_000));
        return new OutageScenario(schedule, window);
    }

    private static int integer(Map<String, String> flags, String name, int fallback) {
        return flags.containsKey(name) ? Integer.parseInt(flags.get(name)) : fallback;
    }

    private static long number(Map<String, String> flags, String name, long fallback) {
        return flags.containsKey(name) ? Long.parseLong(flags.get(name)) : fallback;
    }

    private static CircuitBreaker.Config parseBreaker(String value) {
        String[] parts = value.split(",", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("--breaker requires failureRatePercent,window,cooldownMs");
        }
        return new CircuitBreaker.Config(Double.parseDouble(parts[0]), Integer.parseInt(parts[1]),
                Long.parseLong(parts[2]));
    }

    private static List<LoadSimulation.Strategy> parseStrategies(String value) {
        List<LoadSimulation.Strategy> strategies = new ArrayList<>();
        for (String name : value.split(",", -1)) {
            LoadSimulation.Strategy strategy = LoadSimulation.Strategy.valueOf(
                    name.trim().toUpperCase(Locale.ROOT));
            if (strategies.contains(strategy)) {
                throw new IllegalArgumentException("Duplicate strategy " + name);
            }
            strategies.add(strategy);
        }
        return List.copyOf(strategies);
    }
}
