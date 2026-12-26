package dev.retrylab;

import dev.retrylab.cli.RetryLabClient;
import dev.retrylab.export.SimulationExport;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.TestResponse;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RetryCliTest {
    private static final URI URI_FOR_TEST = URI.create("http://127.0.0.1/simulate");
    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final FakeTime time = new FakeTime();

    @Test
    void uncheckedIoFailureIsReportedWithoutAStackTrace() {
        int status = RetryLabClient.run(new String[]{"fixed"}, out, err, command -> {
            throw new UncheckedIOException(new IOException("stream failed"));
        }, URI_FOR_TEST);

        assertEquals(1, status);
        assertTrue(errors().contains("stream failed"));
        assertFalse(errors().contains("\tat "));
        assertTrue(output().isEmpty());
    }

    @Test
    void clientReturnsUsageErrorWithoutSendingRequests() {
        RetryExecutor executor = neverSend();
        for (String[] args : new String[][]{
                {}, {"unknown"}, {"fixed", "0"}, {"fixed", "abc"},
                {"fixed", "2", "-1"}, {"fixed", "2", "100", "extra"}
        }) {
            assertEquals(2, runClient(args, out, err, executor, URI_FOR_TEST));
        }
        assertTrue(errors().contains("Usage: RetryLabClient"));
    }

    @Test
    void clientReturnsSuccessAndPrintsHistoryWithFakeTime() {
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request ->
                calls.incrementAndGet() == 1
                        ? TestResponse.of(request, 503, "2")
                        : TestResponse.of(request, 200, null), time, time);

        int code = runClient(new String[]{"FIXED", "2", "250"},
                out, err, executor, URI_FOR_TEST);

        assertEquals(0, code);
        assertEquals(2, calls.get());
        assertEquals(List.of(250L), time.sleeps());
        assertTrue(output().contains("HTTP 503"));
        assertTrue(output().contains("HTTP 200"));
        assertTrue(output().contains("250 ms"));
        assertTrue(output().contains("Outcome: SUCCESS"));
        assertTrue(output().contains("Total attempts: 2"));
        assertTrue(output().contains("Success: Test response"));
    }

    @Test
    void clientNoneModeReturnsFailureAfterOneAttempt() {
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, time);

        assertEquals(1, runClient(new String[]{"none", "9"},
                out, err, executor, URI_FOR_TEST));
        assertEquals(1, calls.get());
        assertTrue(output().contains("RETRIES_EXHAUSTED"));
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void clientReportsExhaustedConnectionError() {
        RetryExecutor executor = new RetryExecutor(request -> {
            throw new IOException("test failure");
        }, time, time);

        assertEquals(1, runClient(new String[]{"exponential", "2", "20"},
                out, err, executor, URI_FOR_TEST));
        assertTrue(output().contains("IOException"));
        assertTrue(output().contains("RETRIES_EXHAUSTED"));
        assertTrue(errors().contains("test failure"));
        assertEquals(List.of(20L), time.sleeps());
    }

    @Test
    void clientReportsNonRetryableFailure() {
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, 404, null), time, time);

        assertEquals(1, runClient(new String[]{"fixed"},
                out, err, executor, URI_FOR_TEST));
        assertTrue(output().contains("NON_RETRYABLE_FAILURE"));
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void clientReportsInterruptionAndKeepsInterruptFlag() {
        RetryExecutor executor = new RetryExecutor(request -> {
            throw new InterruptedException("test");
        }, time, time);

        try {
            assertEquals(1, runClient(new String[]{"fixed"},
                    out, err, executor, URI_FOR_TEST));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(errors().contains("interrupted"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void comparisonRejectsInvalidArgumentsWithoutStartingScenarios() {
        RetryExecutor executor = neverSend();
        for (String[] args : new String[][]{
                {"1"}, {"1", "0", "5"}, {"-1", "2", "5"},
                {"1", "2", "-5"}, {"1", "2", "5", "-1"}, {"1", "x", "5"}
        }) {
            assertEquals(2, RetryComparison.run(args, out, err, executor));
        }
        assertTrue(errors().contains("Usage: RetryComparison"));
    }

    @Test
    void comparisonPrintsAllScenariosEvenWhenSomeFail() {
        try (HttpClient client = HttpClient.newHttpClient()) {
            RetryExecutor executor = new RetryExecutor(client, time, time);
            assertEquals(0, RetryComparison.run(new String[]{"2", "3", "0", "0"},
                    out, err, executor));
        }

        assertTrue(output().contains("None"));
        assertTrue(output().contains("Fixed"));
        assertTrue(output().contains("Exponential jitter"));
        assertTrue(output().contains("RETRIES_EXHAUSTED"));
        assertTrue(output().contains("SUCCESS"));
        assertTrue(output().contains("Comparison Results"));
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void comparisonReportsInterruptionAndKeepsInterruptFlag() {
        RetryExecutor executor = new RetryExecutor(request -> {
            throw new InterruptedException("test");
        }, time, time);

        try {
            assertEquals(1, RetryComparison.run(new String[]{"1", "2", "0"},
                    out, err, executor));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(errors().contains("interrupted"));
        } finally {
            Thread.interrupted();
        }
    }

    private int runClient(String[] args, PrintStream out, PrintStream err,
                          RetryExecutor executor, URI uri) {
        return RetryLabClient.run(args, out, err, command -> SimulationExport.printClient(command.mode(),
                () -> LoadSimulation.runClient(executor, command.request(), command.mode(),
                        command.attempts(), command.maxDelayMillis(), out, err), out, err), uri);
    }

    private RetryExecutor neverSend() {
        return new RetryExecutor(request -> {
            throw new AssertionError("Unexpected HTTP request");
        }, time, time);
    }

    private String output() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String errors() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }
}
