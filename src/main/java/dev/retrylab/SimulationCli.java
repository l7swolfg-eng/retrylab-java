package dev.retrylab;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.Set;

final class SimulationCli {
    private SimulationCli() {
    }

    record Options(LoadSimulation.Config config, List<LoadSimulation.Strategy> strategies, Path outputDirectory) {
        Options {
            strategies = List.copyOf(strategies);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            err.println("Invalid simulation arguments: " + e.getMessage());
            printUsage(err);
            return 2;
        }

        LoadSimulation.Config config = options.config();
        if (config.outage() == null) {
            out.println("Scenario: burst");
        } else {
            OutageScenario outage = config.outage();
            out.printf(Locale.ROOT, "Scenario: outage, %d clients/s for %d ms, outage [%d, %d) ms%n",
                    outage.schedule().ratePerSecond(), outage.schedule().durationMillis(),
                    outage.window().startMillis(), outage.window().endMillis());
        }
        out.printf(Locale.ROOT,
                "Load simulation: %d clients, capacity %d, processing %d ms, seed %d, runs %d%n",
                config.clients(), config.serverMode().maxInFlight(),
                config.serverMode().processingMillis(), config.seed(), config.runs());
        out.printf(Locale.ROOT, "Max attempts: %d; initial delay: %d ms; max delay: %d ms%n",
                config.policy().maxAttempts(), config.initialDelayMillis(),
                config.policy().maxDelayMillis());
        out.println("Retry-After (seconds): " + (config.serverMode().retryAfterSeconds() == null
                ? "none" : config.serverMode().retryAfterSeconds()));

        out.println("Retry budget: " + (config.budget() == null ? "disabled"
                : config.budget()));
        out.println("Circuit breaker: " + (config.breaker() == null ? "disabled"
                : config.breaker()));

        try {
            if (options.outputDirectory() != null) {
                Files.createDirectories(options.outputDirectory());
            }
            List<LoadSimulation.StrategySummary> results = LoadSimulation.compare(config, options.strategies());
            printResults(results, out);
            if (options.outputDirectory() != null) {
                SimulationExport.write(options.outputDirectory(), config, results, args);
                out.println("Results written to " + options.outputDirectory());
            }
            return 0;
        } catch (IOException e) {
            err.println("Could not run simulation: " + e);
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Simulation interrupted.");
            return 1;
        }
    }

    static Options parse(String[] args) {
        int clients = 200;
        String scenario = "burst";
        int rate = 100;
        long duration = 10_000;
        long outageStart = 3_000;
        long outageEnd = 6_000;
        int capacity = 20;
        int runs = 1;
        int maxAttempts = 5;
        long initialDelay = 100;
        long maxDelay = RetryPolicy.DEFAULT_MAX_DELAY_MILLIS;
        long processing = 100;
        long seed = 42;
        Long retryAfter = null;
        Path outputDirectory = null;
        Double budgetRatio = null;
        int budgetCapacity = RetryBudget.DEFAULT_CAPACITY;
        CircuitBreaker.Config breaker = null;
        List<LoadSimulation.Strategy> strategies = List.of(
                LoadSimulation.Strategy.FIXED, LoadSimulation.Strategy.EXPONENTIAL,
                LoadSimulation.Strategy.JITTER);

        Set<String> seen = new HashSet<>();
        for (int i = 0; i < args.length; i += 2) {
            String flag = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + flag);
            }
            if (!seen.add(flag)) {
                throw new IllegalArgumentException("Duplicate flag " + flag);
            }

            String value = args[i + 1];
            switch (flag) {
                case "--clients" -> clients = Integer.parseInt(value);
                case "--scenario" -> scenario = value;
                case "--out" -> {
                    if (value.isBlank()) {
                        throw new IllegalArgumentException("--out requires a directory path");
                    }
                    outputDirectory = Path.of(value);
                }
                case "--rate" -> rate = Integer.parseInt(value);
                case "--duration-ms" -> duration = Long.parseLong(value);
                case "--outage-start-ms" -> outageStart = Long.parseLong(value);
                case "--outage-end-ms" -> outageEnd = Long.parseLong(value);
                case "--capacity" -> capacity = Integer.parseInt(value);
                case "--runs" -> runs = Integer.parseInt(value);
                case "--max-attempts" -> maxAttempts = Integer.parseInt(value);
                case "--initial-delay-ms" -> initialDelay = Long.parseLong(value);
                case "--max-delay-ms" -> maxDelay = Long.parseLong(value);
                case "--processing-ms" -> processing = Long.parseLong(value);
                case "--seed" -> seed = Long.parseLong(value);
                case "--retry-after-seconds" -> retryAfter = Long.parseLong(value);
                case "--strategies" -> strategies = parseStrategies(value);
                case "--budget" -> budgetRatio = Double.parseDouble(value);
                case "--budget-capacity" -> budgetCapacity = Integer.parseInt(value);
                case "--breaker" -> breaker = parseBreaker(value);
                default -> throw new IllegalArgumentException("Unknown flag " + flag);
            }
        }

        if (budgetRatio == null && seen.contains("--budget-capacity")) {
            throw new IllegalArgumentException("--budget-capacity requires --budget");
        }
        RetryBudget.Config budget = budgetRatio == null ? null
                : new RetryBudget.Config(budgetRatio, budgetCapacity);
        OutageScenario outage = null;
        switch (scenario) {
            case "burst" -> {
                if (seen.contains("--rate") || seen.contains("--duration-ms")
                        || seen.contains("--outage-start-ms") || seen.contains("--outage-end-ms")) {
                    throw new IllegalArgumentException("Outage timing flags require --scenario outage");
                }
            }
            case "outage" -> {
                if (seen.contains("--clients")) {
                    throw new IllegalArgumentException("--clients is burst-only; use --rate and --duration-ms");
                }
                outage = new OutageScenario(new ArrivalSchedule(rate, duration),
                        new OutageWindow(outageStart, outageEnd));
                clients = outage.schedule().clientCount();
            }
            default -> throw new IllegalArgumentException("Unknown scenario: " + scenario);
        }
        return new Options(new LoadSimulation.Config(clients,
                new ServerMode.Capacity(capacity, processing, retryAfter),
                new RetryPolicy(maxAttempts, maxDelay), initialDelay, seed, runs, budget, breaker, outage), strategies, outputDirectory);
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
        return strategies;
    }

    static void printResults(List<LoadSimulation.StrategySummary> results, PrintStream out) {
        out.println("\nComparison (median of each metric across runs)");
        String format = "%-12s %8s %8s %8s %15s %10s %12s %10s %8s %7s %13s %14s %10s %10s %13s%n";
        out.printf(format, "Strategy", "Sent", "Received", "Rejected", "Peak b1+/100ms",
                "Reject %", "Req/success", "All(ms)", "Success", "Gave up", "Budget blocks",
                "Breaker blocks", "p50(ms)",
                "p95(ms)", "Give-up p50");
        for (LoadSimulation.StrategySummary row : results) {
            SimulationSummary m = row.median();
            out.printf(format, row.strategy().name().toLowerCase(Locale.ROOT),
                    format(m.totalRequestsSent()), format(m.requestsReceived()),
                    format(m.requestsRejected()), format(m.peakRequestsAfterBucketZero()),
                    formatPercentage(m.rejectionRate()),
                    formatRatio(m.requestsPerSuccessfulClient()),
                    format(m.allClientsFinishedMillis()), format(m.successfulClients()),
                    format(m.clientsGaveUp()), format(m.budgetPrevented()), format(m.breakerPrevented()),
                    format(m.successP50Millis()),
                    format(m.successP95Millis()), format(m.giveUpP50Millis()));
        }
        out.println("p50/p95: successful clients only; give-up p50: unsuccessful clients only (ms).");
        out.println("Peak b1+/100ms excludes bucket 0; Reject % = rejected / received.");
        out.println("Req/success = all logical sends / successful clients.");
        out.println("Budget/breaker blocks count prevented sends, not attempts or server rejections.");
        out.println("N/A: no defined values across runs; undefined ratios and percentiles are omitted from medians.");

        if (!results.isEmpty() && results.getFirst().median().outage().isPresent()) {
            printOutageResults(results, out);
        }
    }

    private static void printOutageResults(List<LoadSimulation.StrategySummary> results, PrintStream out) {
        out.println("\nOutage metrics (median across runs)");
        String format = "%-12s %15s %15s %14s %12s %12s %12s %14s %15s%n";
        out.printf(format, "Strategy", "Outage received", "Outage originals", "Amplification",
                "Before %", "During %", "After %", "Recovery(ms)", "Recovered runs");
        for (LoadSimulation.StrategySummary row : results) {
            SimulationSummary.OutageSummary outage = row.median().outage().orElseThrow();
            out.printf(format, row.strategy().name().toLowerCase(Locale.ROOT),
                    format(outage.requestsReceivedDuringOutage()),
                    format(outage.originalArrivalsDuringOutage()),
                    formatRatio(outage.retryAmplification()),
                    formatPercentage(outage.beforeSuccessRate()),
                    formatPercentage(outage.duringSuccessRate()),
                    formatPercentage(outage.afterSuccessRate()),
                    format(outage.recoveryMillis()),
                    outage.recoveredRuns() + "/" + outage.totalRuns());
        }
        out.println("Cohorts use scheduled originals, including breaker-blocked requests.");
        out.println("Recovery is the end of the first three consecutive full post-outage arrival buckets");
        out.println("with combined success >= 95%, relative to outage end; N/A if no run qualifies.");
    }

    private static String formatPercentage(OptionalDouble value) {
        return value.isPresent()
                ? String.format(Locale.ROOT, "%.2f%%", value.getAsDouble() * 100)
                : "N/A";
    }

    private static String formatRatio(OptionalDouble value) {
        return value.isPresent()
                ? String.format(Locale.ROOT, "%.2f", value.getAsDouble()) : "N/A";
    }

    private static String format(OptionalDouble value) {
        return value.isPresent() ? format(value.getAsDouble()) : "N/A";
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, value == Math.rint(value) ? "%.0f" : "%.1f", value);
    }

    static void printUsage(PrintStream err) {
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
