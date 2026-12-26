package dev.retrylab.export;

import dev.retrylab.server.ServerMode;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.simulation.OutageScenario;
import dev.retrylab.simulation.SimulationSummary;

import java.io.IOException;
import java.io.PrintStream;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.concurrent.Callable;

/** Formats single-request and load reports for the console and the file system. */
public final class SimulationExport {
    private SimulationExport() {
    }

    /**
     * Prints a single-request report using a local HTTP client.
     * @param request HTTP request to send
     * @param mode single-client delay mode
     * @param attempts maximum sends including the original
     * @param cap optional upper bound on each wait in milliseconds
     * @param out normal output stream
     * @param err diagnostic stream
     * @return zero on success or one on failure, including interruption
     */
    public static int printClient(HttpRequest request, String mode, int attempts,
                                  OptionalLong cap, PrintStream out, PrintStream err) {
        return printClient(mode, () -> LoadSimulation.runClient(request, mode, attempts, cap, out, err),
                out, err);
    }

    /**
     * Prints the chosen strategy and handles a failed or interrupted report.
     * @param mode single-client delay mode
     * @param operation request report that returns true on success
     * @param out normal output stream
     * @param err diagnostic stream
     * @return zero on success or one on failure
     */
    public static int printClient(String mode, Callable<Boolean> operation, PrintStream out, PrintStream err) {
        out.println("Retry strategy: " + mode);
        try {
            return operation.call() ? 0 : 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Request interrupted.");
            return 1;
        } catch (Exception e) {
            err.println("Request failed: " + e);
            return 1;
        }
    }

    /**
     * Replaces the five named reports while leaving other directory entries intact.
     * @param directory destination for the five generated files
     * @param config settings shared by the runs
     * @param results strategy summaries in display order
     * @param args original simulation flags for the reproduction command
     * @throws IOException if a directory or report cannot be written
     */
    public static void write(Path directory, LoadSimulation.Config config,
                             List<LoadSimulation.StrategySummary> results, String[] args) throws IOException {
        Files.createDirectories(directory);
        write(directory, "summary.csv", SimulationCsv.summary(config, results));
        write(directory, "runs.csv", SimulationCsv.runs(config, results));
        write(directory, "timeline.csv", SimulationCsv.timeline(config, results));
        write(directory, "timeline.svg", TimelineSvg.render(config, results));
        write(directory, "config.txt", configuration(config, args));
    }

    static String configuration(LoadSimulation.Config config, String[] args) {
        StringBuilder output = new StringBuilder("command=java -jar target/retrylab.jar simulate");
        // Quote each original argument for POSIX shells, including paths with spaces or apostrophes.
        for (String arg : args) {
            output.append(" '").append(arg.replace("'", "'\"'\"'")).append("'");
        }
        return output.append("\nscenario=").append(SimulationCsv.scenario(config))
                .append("\nseed=").append(config.seed())
                .append("\nruns=").append(config.runs()).append('\n').toString();
    }

    private static void write(Path directory, String file, String content) throws IOException {
        // writeString creates missing files and truncates existing files of the same name.
        Files.writeString(directory.resolve(file), content, StandardCharsets.UTF_8);
    }

    /**
     * Describes the resolved scenario and guards before traffic starts.
     * @param config settings shared by the runs
     * @param out normal output stream
     */
    public static void printConfiguration(LoadSimulation.Config config, PrintStream out) {
        if (config.outage() == null) {
            out.println("Scenario: burst");
        } else {
            OutageScenario outage = config.outage();
            out.printf(Locale.ROOT, "Scenario: outage, %d clients/s for %d ms, outage [%d, %d) ms%n",
                    outage.schedule().ratePerSecond(), outage.schedule().durationMillis(),
                    outage.window().startMillis(), outage.window().endMillis());
        }
        ServerMode.Capacity capacity = config.serverMode();
        out.printf(Locale.ROOT,
                "Load simulation: %d clients, capacity %d, processing %d ms, seed %d, runs %d%n",
                config.clients(), capacity.maxInFlight(),
                capacity.processingMillis(), config.seed(), config.runs());
        out.printf(Locale.ROOT, "Max attempts: %d; initial delay: %d ms; max delay: %d ms%n",
                config.maxAttempts(), config.initialDelayMillis(),
                config.maxDelayMillis());
        out.println("Retry-After (seconds): " + (capacity.retryAfterSeconds() == null
                ? "none" : capacity.retryAfterSeconds()));

        out.println("Retry budget: " + config.budgetDescription());
        out.println("Circuit breaker: " + config.breakerDescription());
    }

    /**
     * Formats the strategy comparison and any outage cohorts using the original column units.
     * @param results strategy summaries in display order
     * @param out normal output stream
     */
    public static void printResults(List<LoadSimulation.StrategySummary> results, PrintStream out) {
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
}
