package dev.retrylab.retry;

import dev.retrylab.server.RetryLabServer;
import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.retrylab.retry.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class RetryExecutorTest {
    private static final HttpRequest REQUEST = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1/simulate")).GET().build();

    @Test
    void retriesTwiceBeforeSuccess() throws Exception {
        FakeTime time = new FakeTime();
        RetryLabServer server = new RetryLabServer(2, 0);
        server.start();

        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            RetryExecutor executor = new RetryExecutor(client, time, time);
            RetryExecutor.Result result = executor.execute(
                    request, new FixedDelayStrategy(0), new RetryPolicy(3, 30_000));

            assertEquals(SUCCESS, result.outcome());
            assertEquals(200, result.statusCode());
            assertEquals(3, result.attempts());
            assertTrue(result.body().contains("Attempt 3"));
            assertEquals(3, result.history().size());
            assertTrue(time.sleeps().isEmpty());
        } finally {
            server.stop();
        }
    }

    @Test
    void noRetrySendsOnlyOneRequest() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                REQUEST, new FixedDelayStrategy(0), new RetryPolicy(1, 30_000));

        assertEquals(RETRIES_EXHAUSTED, result.outcome());
        assertEquals(503, result.statusCode());
        assertEquals(1, result.attempts());
        assertEquals(1, calls.get());
        assertEquals(1, result.history().size());
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void nonRetryableErrorStopsImmediately() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 404, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                REQUEST, new FixedDelayStrategy(100), new RetryPolicy(4, 30_000));

        assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
        assertEquals(404, result.statusCode());
        assertEquals(1, result.attempts());
        assertEquals(1, calls.get());
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void stopsAfterMaximumAttempts() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                REQUEST, new FixedDelayStrategy(50), new RetryPolicy(3, 30_000));

        assertEquals(RETRIES_EXHAUSTED, result.outcome());
        assertEquals(503, result.statusCode());
        assertEquals(3, result.attempts());
        assertEquals(3, calls.get());
        assertEquals(List.of(50L, 50L), time.sleeps());
        assertEquals(List.of(0L, 50L, 50L), delays(result));
    }

    @Test
    void measuresElapsedTimeIncludingRetryDelay() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            time.advance(5);
            return TestResponse.of(request, 503, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                REQUEST, new FixedDelayStrategy(50), new RetryPolicy(2, 30_000));

        assertEquals(503, result.statusCode());
        assertEquals(2, result.attempts());
        assertEquals(2, calls.get());
        assertEquals(60, result.elapsedMillis());
        assertEquals(List.of(50L), time.sleeps());
    }

    @Test
    void recordsExponentialRetryDelays() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new ExponentialBackoffStrategy(10),
                new RetryPolicy(3, 30_000),
                TestResponse.of(REQUEST, 503, null),
                TestResponse.of(REQUEST, 503, null),
                TestResponse.of(REQUEST, 200, null));

        assertEquals(List.of(
                new RetryExecutor.Attempt(1, 503, null, 0, null),
                new RetryExecutor.Attempt(2, 503, null, 10, null),
                new RetryExecutor.Attempt(3, 200, null, 20, null)
        ), result.history());
        assertEquals(List.of(10L, 20L), time.sleeps());
        assertEquals(200, result.statusCode());
        assertEquals(3, result.attempts());
        assertEquals(30, result.elapsedMillis());
        assertThrows(UnsupportedOperationException.class, () -> result.history().clear());
    }

    @Test
    void rejectsInvalidAttemptLimit() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(0, 30_000));
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(-1, 30_000));
    }

    @Test
    void retriesEveryRetryableStatus() throws Exception {
        for (int status : new int[]{429, 502, 503, 504}) {
            FakeTime time = new FakeTime();
            RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                    new RetryPolicy(2, 30_000),
                    TestResponse.of(REQUEST, status, null),
                    TestResponse.of(REQUEST, 200, null));

            assertEquals(SUCCESS, result.outcome());
            assertEquals(2, result.attempts());
            assertEquals(status, result.history().getFirst().statusCode());
            assertEquals(List.of(10L), time.sleeps());
        }
    }

    @Test
    void otherHttpStatusesStopImmediately() throws Exception {
        for (int status : new int[]{300, 400, 401, 403, 404, 408, 500, 501, 505}) {
            FakeTime time = new FakeTime();
            RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                    new RetryPolicy(4, 30_000), TestResponse.of(REQUEST, status, "5"));

            assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
            assertEquals(status, result.statusCode());
            assertEquals(1, result.attempts());
            assertEquals("5", result.history().getFirst().retryAfter());
            assertTrue(time.sleeps().isEmpty());
        }
    }

    @Test
    void everySuccessfulStatusStopsImmediately() throws Exception {
        for (int status : new int[]{200, 201, 204, 206, 299}) {
            FakeTime time = new FakeTime();
            RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                    new RetryPolicy(4, 30_000), TestResponse.of(REQUEST, status, null));

            assertEquals(SUCCESS, result.outcome());
            assertEquals(status, result.statusCode());
            assertNull(result.exception());
            assertEquals(1, result.attempts());
            assertEquals("Test response", result.body());
            assertTrue(time.sleeps().isEmpty());
        }
    }

    @Test
    void retriesConnectionIOExceptionAndPreservesHistory() throws Exception {
        FakeTime time = new FakeTime();
        IOException first = new ConnectException("connection refused");
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(12),
                new RetryPolicy(2, 30_000), first, TestResponse.of(REQUEST, 200, null));

        assertEquals(SUCCESS, result.outcome());
        assertEquals(200, result.statusCode());
        assertNull(result.exception());
        assertEquals(new RetryExecutor.Attempt(1, null, first, 0, null),
                result.history().getFirst());
        assertEquals(List.of(0L, 12L), delays(result));
        assertEquals(List.of(12L), time.sleeps());
    }

    @Test
    void returnsFinalIOExceptionWhenAttemptsExhausted() throws Exception {
        FakeTime time = new FakeTime();
        IOException failure = new IOException("connection reset");
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(15),
                new RetryPolicy(2, 30_000),
                TestResponse.of(REQUEST, 503, null), failure);

        assertEquals(RETRIES_EXHAUSTED, result.outcome());
        assertNull(result.statusCode());
        assertNull(result.body());
        assertSame(failure, result.exception());
        assertEquals(List.of(0L, 15L), delays(result));
        assertEquals(2, result.attempts());
        assertEquals(List.of(15L), time.sleeps());
    }

    @Test
    void nonRetryableResponseAfterAConnectionErrorIsNotExhaustion() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                new RetryPolicy(2, 30_000),
                new IOException("temporary failure"), TestResponse.of(REQUEST, 400, null));

        assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
        assertEquals(400, result.statusCode());
        assertNull(result.exception());
        assertEquals(2, result.attempts());
    }

    @Test
    void retryAfterDeltaSecondsOverridesShorterStrategy() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(100),
                new RetryPolicy(2, 30_000),
                TestResponse.of(REQUEST, 429, "3"),
                TestResponse.of(REQUEST, 200, null));

        assertEquals(List.of(3000L), time.sleeps());
        assertEquals(List.of(0L, 3000L), delays(result));
        assertEquals("3", result.history().getFirst().retryAfter());
        assertNull(result.history().getLast().retryAfter());
        assertEquals(3000, result.elapsedMillis());
    }

    @Test
    void retryAfterHttpDateUsesInjectedWallClockAfterResponse() throws Exception {
        FakeTime time = new FakeTime();
        String header = "Thu, 1 Jan 2026 00:00:05 GMT";
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            if (calls.incrementAndGet() == 1) {
                time.advance(1250);
                return TestResponse.of(request, 503, header);
            }
            return TestResponse.of(request, 200, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(REQUEST,
                new FixedDelayStrategy(100), new RetryPolicy(2, 30_000));

        assertEquals(List.of(3750L), time.sleeps());
        assertEquals(List.of(0L, 3750L), delays(result));
        assertEquals(header, result.history().getFirst().retryAfter());
        assertEquals(5000, result.elapsedMillis());
    }

    @Test
    void strategyWinsWhenLongerAndInvalidOrPastHeadersAreIgnored() throws Exception {
        for (String header : new String[]{"1", "0", "invalid", "-1", "",
                "Wed, 31 Dec 2025 23:59:00 GMT"}) {
            FakeTime time = new FakeTime();
            RetryExecutor.Result result = execute(time, new FixedDelayStrategy(2000),
                    new RetryPolicy(2, 30_000),
                    TestResponse.of(REQUEST, 503, header),
                    TestResponse.of(REQUEST, 200, null));

            assertEquals(List.of(2000L), time.sleeps());
            assertEquals(List.of(0L, 2000L), delays(result));
            assertEquals(header, result.history().getFirst().retryAfter());
        }
    }

    @Test
    void capsBothStrategyAndRetryAfterIncludingOverflow() throws Exception {
        for (String header : new String[]{"100", "999999999999999999999999999",
                "Thu, 1 Jan 2026 00:05:00 GMT"}) {
            FakeTime time = new FakeTime();
            RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                    new RetryPolicy(2, 500),
                    TestResponse.of(REQUEST, 503, header),
                    TestResponse.of(REQUEST, 200, null));

            assertEquals(List.of(0L, 500L), delays(result));
            assertEquals(List.of(500L), time.sleeps());
        }

        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(2000),
                new RetryPolicy(2, 500),
                TestResponse.of(REQUEST, 503, null),
                TestResponse.of(REQUEST, 200, null));

        assertEquals(List.of(0L, 500L), delays(result));
        assertEquals(List.of(500L), time.sleeps());
    }

    @Test
    void zeroCapAllowsImmediateRetriesWithoutSleeping() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(1000),
                new RetryPolicy(2, 0), TestResponse.of(REQUEST, 503, "5"),
                TestResponse.of(REQUEST, 200, null));

        assertEquals(List.of(0L, 0L), delays(result));
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void exhaustedResponseDoesNotScheduleAnotherDelay() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = execute(time, new FixedDelayStrategy(10),
                new RetryPolicy(1, 30_000), TestResponse.of(REQUEST, 429, "60"));

        assertEquals(RETRIES_EXHAUSTED, result.outcome());
        assertEquals("60", result.history().getFirst().retryAfter());
        assertEquals(List.of(0L), delays(result));
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void interruptionDuringSendIsPropagatedAndRestoresInterruptFlag() {
        FakeTime time = new FakeTime();
        InterruptedException failure = new InterruptedException("send interrupted");
        RetryExecutor executor = new RetryExecutor(request -> {
            throw failure;
        }, time, time);

        try {
            assertSame(failure, assertThrows(InterruptedException.class,
                    () -> executor.execute(REQUEST, new FixedDelayStrategy(10),
                            new RetryPolicy(3, 30_000))));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(time.sleeps().isEmpty());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptionDuringSleepIsPropagatedAndPreventsNextAttempt() {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        InterruptedException failure = new InterruptedException("sleep interrupted");
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, millis -> {
            throw failure;
        });

        try {
            assertSame(failure, assertThrows(InterruptedException.class,
                    () -> executor.execute(REQUEST, new FixedDelayStrategy(10),
                            new RetryPolicy(3, 30_000))));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, calls.get());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void policyRejectsNegativeCapAndStrategyDelay() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(1, -1));
        RetryPolicy policy = new RetryPolicy(2, 100);
        assertThrows(IllegalArgumentException.class,
                () -> policy.delayMillis(-1, null, FakeTime.START));
    }

    private static RetryExecutor.Result execute(
            FakeTime time, RetryStrategy strategy, RetryPolicy policy, Object... script
    ) throws InterruptedException {
        Deque<Object> responses = new ArrayDeque<>(List.of(script));
        RetryExecutor executor = new RetryExecutor(request -> {
            Object next = responses.removeFirst();
            if (next instanceof IOException exception) {
                throw exception;
            }
            return (TestResponse) next;
        }, time, time);

        RetryExecutor.Result result = executor.execute(REQUEST, strategy, policy);
        assertTrue(responses.isEmpty(), "All scripted attempts should be consumed");
        return result;
    }

    private static List<Long> delays(RetryExecutor.Result result) {
        return result.history().stream().map(RetryExecutor.Attempt::delayBeforeMillis).toList();
    }
}
