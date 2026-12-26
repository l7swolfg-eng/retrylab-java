package dev.retrylab;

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

import static org.junit.jupiter.api.Assertions.*;

class SimulationCommandTest {
    @TempDir
    Path temp;

    @Test
    void invalidNumbersAndPathsUseTheUsageErrorPathBeforeStartingClients() {
        for (String[] args : new String[][]{
                {"simulate", "--runs", "2147483648"},
                {"simulate", "--duration-ms", "invalid", "--scenario", "outage"},
                {"simulate", "--out", "bad" + (char) 0}
        }) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ByteArrayOutputStream errors = new ByteArrayOutputStream();
            int code = RetryComparison.run(args, new PrintStream(output), new PrintStream(errors));
            String message = errors.toString(StandardCharsets.UTF_8);

            assertEquals(2, code);
            assertEquals(0, output.size());
            assertTrue(message.startsWith("Invalid simulation arguments: "));
            assertTrue(message.contains("Usage: RetryComparison simulate"));
            assertFalse(message.contains("\tat "));
        }
    }

    @Test
    void cliWritesRealRunAndReturnsErrorForFileInsteadOfDirectory() throws Exception {
        Path directory = temp.resolve("actual run");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(output, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8);
        String[] args = {"simulate", "--clients", "2", "--capacity", "2", "--strategies", "fixed",
                "--processing-ms", "0", "--max-attempts", "1", "--out", directory.toString()};
        assertEquals(0, RetryComparison.run(args, out, err));
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("Results written to"));
        assertEquals(5, countFiles(directory));
        var raw = rows(Files.readString(directory.resolve("runs.csv"))).getFirst();
        var timeline = rows(Files.readString(directory.resolve("timeline.csv")));
        assertEquals(Long.parseLong(raw.get("requests_received")),
                timeline.stream().mapToLong(row -> Long.parseLong(row.get("received"))).sum());
        assertEquals(Long.parseLong(raw.get("requests_rejected")),
                timeline.stream().mapToLong(row -> Long.parseLong(row.get("rejected"))).sum());

        Path file = Files.writeString(temp.resolve("not-a-directory"), "keep");
        args[args.length - 1] = file.toString();
        assertEquals(1, RetryComparison.run(args, out, err));
        assertEquals("keep", Files.readString(file));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Could not run simulation"));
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
}
