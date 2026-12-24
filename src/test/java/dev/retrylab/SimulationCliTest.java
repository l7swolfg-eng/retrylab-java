package dev.retrylab;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class SimulationCliTest {
    @Test
    void defaultsAndAllFlagsAreParsed() {
        SimulationCli.Options defaults = SimulationCli.parse(new String[]{});
        assertEquals(200, defaults.config().clients());
        assertEquals(new ServerMode.Capacity(20, 100, null), defaults.config().serverMode());
        assertEquals(new RetryPolicy(5, 30_000), defaults.config().policy());
        assertEquals(100, defaults.config().initialDelayMillis());
        assertEquals(42, defaults.config().seed());
        assertEquals(1, defaults.config().runs());
        assertEquals(3, defaults.strategies().size());
        assertNull(defaults.config().budget());
        assertNull(defaults.config().breaker());
        assertNull(defaults.config().outage());
        assertNull(defaults.outputDirectory());

        SimulationCli.Options options = SimulationCli.parse(new String[]{
                "--clients", "20", "--capacity", "5", "--strategies", "jitter,fixed",
                "--seed", "7", "--runs", "3", "--max-attempts", "4",
                "--initial-delay-ms", "25", "--max-delay-ms", "200",
                "--processing-ms", "75", "--retry-after-seconds", "2",
                "--budget", "0.2", "--budget-capacity", "8", "--breaker", "50,20,2000"
        });
        assertEquals(20, options.config().clients());
        assertEquals(new ServerMode.Capacity(5, 75, 2L), options.config().serverMode());
        assertEquals(new RetryPolicy(4, 200), options.config().policy());
        assertEquals(25, options.config().initialDelayMillis());
        assertEquals(7, options.config().seed());
        assertEquals(3, options.config().runs());
        assertEquals(new RetryBudget.Config(0.2, 8), options.config().budget());
        assertEquals(new CircuitBreaker.Config(50, 20, 2000), options.config().breaker());
        assertEquals(new RetryBudget.Config(0.2, 10),
                SimulationCli.parse(new String[]{"--budget", "0.2"}).config().budget());
        assertEquals(List.of(LoadSimulation.Strategy.JITTER, LoadSimulation.Strategy.FIXED),
                options.strategies());
    }

    @Test
    void parsesOutageDefaultsAndExplicitTimingFlags() {
        var defaults = SimulationCli.parse(new String[]{"--scenario", "outage"}).config();
        assertEquals(1000, defaults.clients());
        assertEquals(new OutageScenario(new ArrivalSchedule(100, 10_000),
                new OutageWindow(3000, 6000)), defaults.outage());
        assertNull(SimulationCli.parse(new String[]{"--scenario", "burst", "--clients", "20"})
                .config().outage());

        var configured = SimulationCli.parse(new String[]{"--scenario", "outage", "--rate", "40",
                "--duration-ms", "1500", "--outage-start-ms", "150", "--outage-end-ms", "800"})
                .config();
        assertEquals(60, configured.clients());
        assertEquals(new OutageScenario(new ArrivalSchedule(40, 1500),
                new OutageWindow(150, 800)), configured.outage());
    }

    @Test
    void invalidFlagsReturnUsageError() {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        PrintStream out = new PrintStream(new ByteArrayOutputStream());

        for (String[] args : new String[][]{
                {"simulate", "--clients"}, {"simulate", "--clients", "0"},
                {"simulate", "--capacity", "-1"}, {"simulate", "--runs", "0"},
                {"simulate", "--max-attempts", "0"},
                {"simulate", "--initial-delay-ms", "-1"},
                {"simulate", "--max-delay-ms", "-1"},
                {"simulate", "--processing-ms", "-1"},
                {"simulate", "--retry-after-seconds", "-1"},
                {"simulate", "--seed", "abc"}, {"simulate", "--unknown", "1"},
                {"simulate", "--strategies", "unknown"},
                {"simulate", "--strategies", "fixed,"},
                {"simulate", "--strategies", "fixed,fixed"},
                {"simulate", "--runs", "1", "--runs", "2"},
                {"simulate", "--budget", "-0.1"}, {"simulate", "--budget", "1.1"},
                {"simulate", "--budget", "NaN"}, {"simulate", "--budget-capacity", "10"},
                {"simulate", "--budget", "0.2", "--budget-capacity", "0"},
                {"simulate", "--breaker", "50,20"}, {"simulate", "--breaker", "0,20,2000"},
                {"simulate", "--breaker", "50,0,2000"}, {"simulate", "--breaker", "50,20,-1"},
                {"simulate", "--scenario", "other"},
                {"simulate", "--scenario", "outage", "--clients", "20"},
                {"simulate", "--scenario", "outage", "--rate", "0"},
                {"simulate", "--scenario", "outage", "--duration-ms", "0"},
                {"simulate", "--scenario", "outage", "--outage-start-ms", "-1"},
                {"simulate", "--scenario", "outage", "--outage-start-ms", "6000"},
                {"simulate", "--scenario", "outage", "--outage-end-ms", "10001"},
                {"simulate", "--scenario", "burst", "--rate", "10"},
                {"simulate", "--duration-ms", "1000"},
                {"simulate", "--out"}, {"simulate", "--out", " "},
                {"simulate", "--out", "one", "--out", "two"}
        }) {
            assertEquals(2, RetryComparison.run(args, out, err));
        }
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("Usage: RetryComparison simulate"));
    }

    @Test
    void printsNewMetricsWithPercentagesAndUndefinedRatios() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        SimulationMetrics mixed = new SimulationMetrics(9, 8, 3, 2, 100, 4, 1, 0, 0,
                OptionalLong.of(20), OptionalLong.of(100), OptionalLong.of(10));
        SimulationMetrics failed = new SimulationMetrics(5, 0, 0, 0, 50, 0, 5, 0, 0,
                OptionalLong.empty(), OptionalLong.empty(), OptionalLong.of(50));

        SimulationCli.printResults(List.of(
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

        SimulationCli.printResults(List.of(new LoadSimulation.StrategySummary(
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

    @Test
    void publicComparisonCommandDispatchesAndPrintsMedianTable() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);

        assertEquals(0, RetryComparison.run(new String[]{
                "simulate", "--clients", "4", "--capacity", "2",
                "--strategies", "fixed,jitter", "--runs", "2",
                "--processing-ms", "0", "--initial-delay-ms", "0", "--max-delay-ms", "0"
        }, out, new PrintStream(new ByteArrayOutputStream())));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("Scenario: burst"));
        assertTrue(!output.contains("Outage metrics"));
        assertTrue(!output.contains("Results written to"));
        assertTrue(output.contains("runs 2"));
        assertTrue(output.contains("median of each metric"));
        assertTrue(output.contains("Peak b1+/100ms"));
        assertTrue(output.contains("Reject %"));
        assertTrue(output.contains("Req/success"));
        assertTrue(output.contains("Budget blocks"));
        assertTrue(output.contains("Breaker blocks"));
        assertTrue(output.contains("Gave up"));
        assertTrue(output.contains("Give-up p50"));
        assertTrue(output.contains("fixed"));
        assertTrue(output.contains("jitter"));
        assertTrue(output.contains("successful clients only"));
    }
}
