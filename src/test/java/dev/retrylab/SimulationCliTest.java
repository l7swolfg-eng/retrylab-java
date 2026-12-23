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

        SimulationCli.Options options = SimulationCli.parse(new String[]{
                "--clients", "20", "--capacity", "5", "--strategies", "jitter,fixed",
                "--seed", "7", "--runs", "3", "--max-attempts", "4",
                "--initial-delay-ms", "25", "--max-delay-ms", "200",
                "--processing-ms", "75", "--retry-after-seconds", "2"
        });
        assertEquals(20, options.config().clients());
        assertEquals(new ServerMode.Capacity(5, 75, 2L), options.config().serverMode());
        assertEquals(new RetryPolicy(4, 200), options.config().policy());
        assertEquals(25, options.config().initialDelayMillis());
        assertEquals(7, options.config().seed());
        assertEquals(3, options.config().runs());
        assertEquals(List.of(LoadSimulation.Strategy.JITTER, LoadSimulation.Strategy.FIXED),
                options.strategies());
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
                {"simulate", "--runs", "1", "--runs", "2"}
        }) {
            assertEquals(2, RetryComparison.run(args, out, err));
        }
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("Usage: RetryComparison simulate"));
    }

    @Test
    void printsNewMetricsWithPercentagesAndUndefinedRatios() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        SimulationMetrics mixed = new SimulationMetrics(9, 8, 3, 2, 100, 4, 1,
                OptionalLong.of(20), OptionalLong.of(100), OptionalLong.of(10));
        SimulationMetrics failed = new SimulationMetrics(5, 0, 0, 0, 50, 0, 5,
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
    void publicComparisonCommandDispatchesAndPrintsMedianTable() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);

        assertEquals(0, RetryComparison.run(new String[]{
                "simulate", "--clients", "4", "--capacity", "2",
                "--strategies", "fixed,jitter", "--runs", "2",
                "--processing-ms", "0", "--initial-delay-ms", "0", "--max-delay-ms", "0"
        }, out, new PrintStream(new ByteArrayOutputStream())));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("runs 2"));
        assertTrue(output.contains("median of each metric"));
        assertTrue(output.contains("Peak b1+/100ms"));
        assertTrue(output.contains("Reject %"));
        assertTrue(output.contains("Req/success"));
        assertTrue(output.contains("Gave up"));
        assertTrue(output.contains("Give-up p50"));
        assertTrue(output.contains("fixed"));
        assertTrue(output.contains("jitter"));
        assertTrue(output.contains("successful clients only"));
    }
}
