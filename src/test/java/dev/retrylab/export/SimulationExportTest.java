package dev.retrylab.export;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.RequestBuckets;
import dev.retrylab.server.ServerMode;
import dev.retrylab.simulation.ArrivalSchedule;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.simulation.OutageScenario;
import dev.retrylab.simulation.SimulationMetrics;
import dev.retrylab.simulation.SimulationSummary;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import static dev.retrylab.retry.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class SimulationExportTest {
    @TempDir
    Path temp;

    @Test
    void snapshotIsImmutableAndMatchesMetrics() {
        var buckets = new ArrayList<>(List.of(new RequestBuckets.Bucket(0, 3, 2),
                new RequestBuckets.Bucket(2, 2, 1)));
        SimulationMetrics metrics = SimulationMetrics.from(List.of(), buckets);
        buckets.clear();
        assertEquals(2, metrics.buckets().size());
        assertEquals(5, metrics.requestsReceived());
        assertEquals(3, metrics.requestsRejected());
        assertEquals(2, metrics.peakRequestsAfterBucketZero());
        assertThrows(UnsupportedOperationException.class, () -> metrics.buckets().clear());
    }

    @Test
    void exportsUnroundedMediansRawRunsAndExactSparseBuckets() {
        var first = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(3, SUCCESS, 40),
                new SimulationMetrics.ClientCompletion(2, RETRIES_EXHAUSTED, 50)),
                List.of(new RequestBuckets.Bucket(0, 4, 3), new RequestBuckets.Bucket(2, 1, 1)));
        var second = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, SUCCESS, 10),
                new SimulationMetrics.ClientCompletion(1, SUCCESS, 20)),
                List.of(new RequestBuckets.Bucket(0, 2, 0)));
        var runs = List.of(first, second);
        var config = new LoadSimulation.Config(2, new ServerMode.Capacity(1, 0, null),
                new RetryPolicy(3, 100), 10, 42, 2);
        var results = List.of(summary(LoadSimulation.Strategy.FIXED, runs),
                summary(LoadSimulation.Strategy.JITTER, runs));

        var medians = rows(SimulationCsv.summary(config, results));
        assertEquals(2, medians.size());
        Map<String, String> m = medians.getFirst();
        assertEquals("burst", m.get("scenario"));
        assertEquals("fixed", m.get("strategy"));
        assertEquals("2", m.get("runs"));
        assertEquals("3.5", m.get("requests_sent"));
        assertEquals("3.5", m.get("requests_received"));
        assertEquals("2.0", m.get("requests_rejected"));
        assertEquals("0.4", m.get("rejection_rate"));
        assertEquals("3.0", m.get("requests_per_successful_client"));
        assertEquals("25.0", m.get("success_p50_ms"));
        assertEquals("50.0", m.get("give_up_p50_ms"));
        assertEquals("", m.get("outage_received"));
        assertEquals("", m.get("recovered_runs"));
        assertEquals("", m.get("budget_ratio"));
        assertEquals("jitter", medians.getLast().get("strategy"));

        var raw = rows(SimulationCsv.runs(config, results));
        assertEquals(4, raw.size());
        assertEquals("1", raw.get(0).get("run"));
        assertEquals("42", raw.get(0).get("run_seed"));
        assertEquals("5", raw.get(0).get("requests_sent"));
        assertEquals("0.8", raw.get(0).get("rejection_rate"));
        assertEquals("2", raw.get(1).get("run"));
        assertEquals("43", raw.get(1).get("run_seed"));
        assertEquals("2", raw.get(1).get("requests_sent"));
        assertEquals("", raw.get(1).get("give_up_p50_ms"));

        var timeline = rows(SimulationCsv.timeline(config, results));
        assertEquals(6, timeline.size());
        assertEquals("2", timeline.get(1).get("bucket_index"));
        assertEquals("200", timeline.get(1).get("bucket_start_ms"));
        assertEquals("1", timeline.get(1).get("received"));
        assertEquals("1", timeline.get(1).get("rejected"));
        assertEquals("2", timeline.get(2).get("run"));
        assertEquals("jitter", timeline.get(3).get("strategy"));
    }

    @Test
    void outageColumnsIncludeCohortsRecoveryAndGuardConfiguration() {
        var scenario = new OutageScenario(new ArrivalSchedule(10, 1000), new OutageWindow(100, 300));
        List<SimulationMetrics.ClientCompletion> clients = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            boolean success = i != 1;
            clients.add(new SimulationMetrics.ClientCompletion(success ? 1 : 0,
                    success ? SUCCESS : CIRCUIT_OPEN, 100L * i, 100L * i + 10));
        }
        var recovered = SimulationMetrics.from(clients, List.of(), scenario, 3);
        var blocked = SimulationMetrics.from(clients.stream()
                .map(c -> new SimulationMetrics.ClientCompletion(0, CIRCUIT_OPEN,
                        c.arrivalMillis(), c.completionMillis())).toList(), List.of(), scenario, 0);
        var config = new LoadSimulation.Config(10, new ServerMode.Capacity(5, 0, 1L),
                new RetryPolicy(3, 100), 10, 7, 2,
                new RetryBudget.Config(0.2, 10), new CircuitBreaker.Config(50, 20, 2000), scenario);
        var results = List.of(summary(LoadSimulation.Strategy.FIXED, List.of(recovered, blocked)));
        Map<String, String> median = rows(SimulationCsv.summary(config, results)).getFirst();
        assertEquals("outage", median.get("scenario"));
        assertEquals("300", median.get("outage_end_ms"));
        assertEquals("10", median.get("rate_per_second"));
        assertEquals("0.2", median.get("budget_ratio"));
        assertEquals("50.0", median.get("breaker_failure_rate_percent"));
        assertEquals("2000", median.get("breaker_cooldown_ms"));
        assertEquals("1.5", median.get("outage_received"));
        assertEquals("2.0", median.get("outage_originals"));
        assertEquals("0.75", median.get("outage_amplification"));
        assertEquals("0.5", median.get("before_success_rate"));
        assertEquals("0.25", median.get("during_success_rate"));
        assertEquals("0.5", median.get("after_success_rate"));
        assertEquals("300.0", median.get("recovery_ms"));
        assertEquals("1", median.get("recovered_runs"));

        var raw = rows(SimulationCsv.runs(config, results));
        assertEquals("3", raw.getFirst().get("outage_received"));
        assertEquals("2", raw.getFirst().get("outage_originals"));
        assertEquals("1.5", raw.getFirst().get("outage_amplification"));
        assertEquals("1.0", raw.getFirst().get("before_success_rate"));
        assertEquals("0.5", raw.getFirst().get("during_success_rate"));
        assertEquals("1.0", raw.getFirst().get("after_success_rate"));
        assertEquals("300", raw.getFirst().get("recovery_ms"));
        assertEquals("", raw.getLast().get("recovery_ms"));
        assertEquals("", raw.getLast().get("success_p95_ms"));
    }

    @Test
    void createsAndOverwritesOnlyNamedFilesAndRecordsExactArguments() throws Exception {
        Path directory = temp.resolve("nested").resolve("Bob's results");
        var config = new LoadSimulation.Config(1, new ServerMode.Capacity(1, 0, null),
                new RetryPolicy(1, 0), 0, 99, 1);
        var run = SimulationMetrics.from(List.of(new SimulationMetrics.ClientCompletion(1, SUCCESS, 0)),
                List.of(new RequestBuckets.Bucket(0, 1, 0)));
        var results = List.of(summary(LoadSimulation.Strategy.FIXED, List.of(run)));
        String[] args = {"--clients", "1", "--seed", "99", "--out", directory.toString()};
        SimulationExport.write(directory, config, results, args);
        assertEquals(5, countFiles(directory));
        for (String file : List.of("summary.csv", "runs.csv", "timeline.csv", "timeline.svg", "config.txt")) {
            assertTrue(Files.size(directory.resolve(file)) > 0);
            Files.writeString(directory.resolve(file), "old sentinel");
        }
        Files.writeString(directory.resolve("unrelated.txt"), "keep");
        SimulationExport.write(directory, config, results, args);
        assertEquals(SimulationCsv.summary(config, results), Files.readString(directory.resolve("summary.csv")));
        assertEquals(SimulationCsv.runs(config, results), Files.readString(directory.resolve("runs.csv")));
        assertEquals(SimulationCsv.timeline(config, results), Files.readString(directory.resolve("timeline.csv")));
        assertEquals(TimelineSvg.render(config, results), Files.readString(directory.resolve("timeline.svg")));
        assertEquals("keep", Files.readString(directory.resolve("unrelated.txt")));
        String text = Files.readString(directory.resolve("config.txt"));
        assertEquals("command=java -jar target/retrylab.jar simulate '--clients' '1' '--seed' '99' '--out' '"
                + directory.toString().replace("'", "'\"'\"'") + "'\nscenario=burst\nseed=99\nruns=1\n", text);
    }

    static LoadSimulation.StrategySummary summary(LoadSimulation.Strategy strategy, List<SimulationMetrics> runs) {
        return new LoadSimulation.StrategySummary(strategy, runs, SimulationSummary.median(runs));
    }

    private static long countFiles(Path path) throws Exception {
        try (var files = Files.list(path)) {
            return files.count();
        }
    }

    private static List<Map<String, String>> rows(String csv) {
        String[] lines = csv.split("\n");
        String[] keys = lines[0].split(",", -1);
        List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String[] values = lines[i].split(",", -1);
            assertEquals(keys.length, values.length);
            Map<String, String> row = new HashMap<>();
            for (int j = 0; j < keys.length; j++) {
                row.put(keys[j], values[j]);
            }
            rows.add(row);
        }
        return rows;
    }

    @Test
    void printsNewMetricsWithPercentagesAndUndefinedRatios() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        SimulationMetrics mixed = new SimulationMetrics(9, 8, 3, 2, 100, 4, 1, 0, 0,
                OptionalLong.of(20), OptionalLong.of(100), OptionalLong.of(10));
        SimulationMetrics failed = new SimulationMetrics(5, 0, 0, 0, 50, 0, 5, 0, 0,
                OptionalLong.empty(), OptionalLong.empty(), OptionalLong.of(50));

        SimulationExport.printResults(List.of(
                new LoadSimulation.StrategySummary(LoadSimulation.Strategy.FIXED,
                        List.of(mixed), SimulationSummary.median(List.of(mixed))),
                new LoadSimulation.StrategySummary(LoadSimulation.Strategy.JITTER,
                        List.of(failed), SimulationSummary.median(List.of(failed)))), out);

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("37.50%"));
        assertTrue(output.contains("2.25"));
        assertTrue(output.contains("N/A"));
        assertTrue(output.contains("excludes bucket 0"));
    }

    @Test
    void printsOutageMetricsOnlyForOutageRuns() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        OutageScenario scenario = new OutageScenario(new ArrivalSchedule(10, 1000),
                new OutageWindow(100, 300));
        SimulationMetrics metrics = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(0, RetryExecutor.Outcome.CIRCUIT_OPEN, 100, 101),
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 200, 201)),
                List.of(), scenario, 3);

        SimulationExport.printResults(List.of(new LoadSimulation.StrategySummary(
                LoadSimulation.Strategy.FIXED, List.of(metrics), SimulationSummary.median(List.of(metrics)))), out);
        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("Outage received"));
        assertTrue(output.contains("Amplification"));
        assertTrue(output.contains("Recovery(ms)"));
        assertTrue(output.contains("1.50"));
        assertTrue(output.contains("50.00%"));
        assertTrue(output.contains("0/1"));
        assertTrue(output.contains("N/A"));
    }
}
