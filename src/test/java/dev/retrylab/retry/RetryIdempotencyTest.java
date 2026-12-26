package dev.retrylab.retry;

import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.retrylab.retry.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class RetryIdempotencyTest {
    private static final URI URI_FOR_TEST = URI.create("http://127.0.0.1/simulate");
    private static final RetryPolicy DEFAULT_POLICY = new RetryPolicy(3, 30_000);
    private static final RetryStrategy STRATEGY = new FixedDelayStrategy(10);

    @Test
    void allIdempotentMethodsCanRetryByDefault() throws Exception {
        for (String method : List.of("GET", "HEAD", "PUT", "DELETE", "OPTIONS", "TRACE")) {
            HttpRequest request = request(method, false);
            FakeTime time = new FakeTime();

            RetryExecutor.Result result = recoverFromStatus(request, DEFAULT_POLICY, time);

            assertRecovered(result, time);
        }
    }

    @Test
    void allIdempotentMethodsCanRetryIoExceptions() throws Exception {
        for (String method : List.of("GET", "HEAD", "PUT", "DELETE", "OPTIONS", "TRACE")) {
            FakeTime time = new FakeTime();

            RetryExecutor.Result result = recoverFromException(
                    request(method, false), DEFAULT_POLICY, time);

            assertRecovered(result, time);
            assertTrue(result.history().getFirst().exception() instanceof IOException);
        }
    }

    @Test
    void postWithoutKeyStopsAfterA503EvenWhenRetryAfterIsPresent() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, "5");
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                request("POST", false), STRATEGY, DEFAULT_POLICY);

        assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
        assertEquals(503, result.statusCode());
        assertEquals(1, calls.get());
        assertEquals(1, result.attempts());
        assertEquals("5", result.history().getFirst().retryAfter());
        assertEquals(0, result.history().getFirst().delayBeforeMillis());
        assertTrue(time.sleeps().isEmpty());
        assertEquals(0, result.elapsedMillis());
    }

    @Test
    void otherNonIdempotentMethodsCannotRetryAnyRetryableStatusWithoutOptIn()
            throws Exception {
        for (String method : List.of("POST", "PATCH", "CUSTOM")) {
            for (int status : new int[]{429, 502, 503, 504}) {
                FakeTime time = new FakeTime();
                AtomicInteger calls = new AtomicInteger();
                RetryExecutor executor = new RetryExecutor(request -> {
                    calls.incrementAndGet();
                    return TestResponse.of(request, status, null);
                }, time, time);

                RetryExecutor.Result result = executor.execute(
                        request(method, false), STRATEGY, DEFAULT_POLICY);

                assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
                assertEquals(status, result.statusCode());
                assertEquals(1, calls.get());
                assertEquals(1, result.attempts());
                assertTrue(time.sleeps().isEmpty());
            }
        }
    }

    @Test
    void nonIdempotentRequestsWithoutKeyCannotRetryIoExceptions() throws Exception {
        for (String method : List.of("POST", "PATCH")) {
            FakeTime time = new FakeTime();
            AtomicInteger calls = new AtomicInteger();
            IOException failure = new IOException("Response lost");

            RetryExecutor executor = new RetryExecutor(request -> {
                calls.incrementAndGet();
                throw failure;
            }, time, time);

            RetryExecutor.Result result = executor.execute(
                    request(method, false), STRATEGY, DEFAULT_POLICY);

            assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
            assertSame(failure, result.exception());
            assertNull(result.statusCode());
            assertEquals(1, calls.get());
            assertEquals(1, result.attempts());
            assertTrue(time.sleeps().isEmpty());
        }
    }

    @Test
    void postWithIdempotencyKeyCanRetry() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = recoverFromStatus(
                request("POST", true), DEFAULT_POLICY, time);

        assertRecovered(result, time);
    }

    @Test
    void postWithIdempotencyKeyCanRetryIoException() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor.Result result = recoverFromException(
                request("POST", true), DEFAULT_POLICY, time);

        assertRecovered(result, time);
    }

    @Test
    void policyOverrideAllowsNonIdempotentStatusAndIoRetries() throws Exception {
        RetryPolicy override = DEFAULT_POLICY.allowNonIdempotent(true);

        for (String method : List.of("POST", "PATCH")) {
            FakeTime statusTime = new FakeTime();
            assertRecovered(recoverFromStatus(request(method, false), override, statusTime),
                    statusTime);

            FakeTime exceptionTime = new FakeTime();
            assertRecovered(recoverFromException(request(method, false), override, exceptionTime),
                    exceptionTime);
        }

        assertTrue(override.allowNonIdempotent());
        assertEquals(DEFAULT_POLICY.maxAttempts(), override.maxAttempts());
        assertEquals(DEFAULT_POLICY.maxDelayMillis(), override.maxDelayMillis());
        assertEquals(DEFAULT_POLICY, override.allowNonIdempotent(false));
    }

    @Test
    void optingInDoesNotChangeTheOriginalPolicy() throws Exception {
        DEFAULT_POLICY.allowNonIdempotent(true);
        assertEquals(false, DEFAULT_POLICY.allowNonIdempotent());

        FakeTime time = new FakeTime();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, 503, null), time, time);

        RetryExecutor.Result result = executor.execute(
                request("POST", false), STRATEGY, DEFAULT_POLICY);

        assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
        assertEquals(1, result.attempts());
    }

    @Test
    void optInDoesNotMakeOtherStatusCodesRetryable() throws Exception {
        for (boolean withKey : new boolean[]{true, false}) {
            FakeTime time = new FakeTime();
            RetryExecutor executor = new RetryExecutor(request ->
                    TestResponse.of(request, 400, null), time, time);

            RetryPolicy policy = withKey ? DEFAULT_POLICY
                    : DEFAULT_POLICY.allowNonIdempotent(true);
            RetryExecutor.Result result = executor.execute(
                    request("POST", withKey), STRATEGY, policy);

            assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
            assertEquals(400, result.statusCode());
            assertEquals(1, result.attempts());
            assertTrue(time.sleeps().isEmpty());
        }
    }

    @Test
    void optedInPostStillRespectsAttemptBudgetAndDelayCap() throws Exception {
        FakeTime time = new FakeTime();
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, "5");
        }, time, time);

        RetryExecutor.Result result = executor.execute(
                request("POST", true), STRATEGY, new RetryPolicy(2, 5));

        assertEquals(RETRIES_EXHAUSTED, result.outcome());
        assertEquals(503, result.statusCode());
        assertEquals(2, calls.get());
        assertEquals(2, result.attempts());
        assertEquals(List.of(5L), time.sleeps());
    }

    @Test
    void blockedPostIsNonRetryableEvenWithOnlyOneAttemptAllowed() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, 503, null), time, time);

        RetryExecutor.Result result = executor.execute(
                request("POST", false), STRATEGY, new RetryPolicy(1, 30_000));

        assertEquals(NON_RETRYABLE_FAILURE, result.outcome());
        assertEquals(1, result.attempts());
        assertTrue(time.sleeps().isEmpty());
    }

    @Test
    void successfulPostWithoutKeyStillSucceeds() throws Exception {
        FakeTime time = new FakeTime();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, 201, null), time, time);

        RetryExecutor.Result result = executor.execute(
                request("POST", false), STRATEGY, DEFAULT_POLICY);

        assertEquals(SUCCESS, result.outcome());
        assertEquals(201, result.statusCode());
        assertEquals(1, result.attempts());
        assertTrue(time.sleeps().isEmpty());
    }

    private static HttpRequest request(String method, boolean withKey) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI_FOR_TEST)
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (withKey) {
            // HTTP header lookup is case-insensitive.
            builder.header("idempotency-key", "request-123");
        }
        return builder.build();
    }

    private static RetryExecutor.Result recoverFromStatus(
            HttpRequest request, RetryPolicy policy, FakeTime time
    ) throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(actual -> {
            assertSame(request, actual);
            int status = calls.incrementAndGet() == 1 ? 503 : 200;
            return TestResponse.of(actual, status, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(request, STRATEGY, policy);
        assertEquals(2, calls.get());
        return result;
    }

    private static RetryExecutor.Result recoverFromException(
            HttpRequest request, RetryPolicy policy, FakeTime time
    ) throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        IOException failure = new IOException("Response lost");
        RetryExecutor executor = new RetryExecutor(actual -> {
            assertSame(request, actual);
            if (calls.incrementAndGet() == 1) {
                throw failure;
            }
            return TestResponse.of(actual, 200, null);
        }, time, time);

        RetryExecutor.Result result = executor.execute(request, STRATEGY, policy);
        assertEquals(2, calls.get());
        assertSame(failure, result.history().getFirst().exception());
        return result;
    }

    private static void assertRecovered(RetryExecutor.Result result, FakeTime time) {
        assertEquals(SUCCESS, result.outcome());
        assertEquals(200, result.statusCode());
        assertEquals(2, result.attempts());
        assertEquals(List.of(10L), time.sleeps());
        assertEquals(10, result.history().getLast().delayBeforeMillis());
        assertEquals(10, result.elapsedMillis());
    }
}
