package dev.retrylab.retry;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.retrylab.protection.CircuitBreaker.State.*;
import static dev.retrylab.retry.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class RetryProtectionTest {
    private static final HttpRequest REQUEST = HttpRequest.newBuilder(
            URI.create("http://127.0.0.1/simulate")).GET().build();
    private static final RetryPolicy POLICY = new RetryPolicy(5, 30_000);
    private static final FixedDelayStrategy IMMEDIATE = new FixedDelayStrategy(0);

    @Test
    void budgetStopsRetryButRetainsActualAttemptHistory() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0.2, 1);
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, time, budget, null);

        RetryExecutor.Result result = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(RETRY_BUDGET_EXHAUSTED, result.outcome());
        assertEquals(2, result.attempts());
        assertEquals(2, calls.get());
        assertEquals(503, result.statusCode());
        assertEquals(0.0, budget.availableTokens());
        assertEquals(2, result.history().size());
    }

    @Test
    void failedOriginalsRefillBudgetAndSuccessOfRetryDoesNotRefillIt() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0.2, 1);
        assertTrue(budget.trySpendRetry());
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            int call = calls.incrementAndGet();
            return TestResponse.of(request, call == 6 ? 200 : 503, null);
        }, time, time, budget, null);

        for (int i = 0; i < 4; i++) {
            assertEquals(RETRIES_EXHAUSTED, executor.execute(REQUEST, IMMEDIATE,
                    new RetryPolicy(1, 30_000)).outcome());
        }
        assertEquals(0.8, budget.availableTokens());
        RetryExecutor.Result result = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(SUCCESS, result.outcome());
        assertEquals(2, result.attempts());
        assertEquals(6, calls.get());
        assertEquals(0.0, budget.availableTokens());
    }

    @Test
    void breakerBlocksOriginalRequestWithoutInventingHistoryOrResponse() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(50, 2, 100), time);
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, calls.incrementAndGet() == 1 ? 503 : 200, null),
                time, time, null, breaker);

        assertEquals(SUCCESS, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(OPEN, breaker.state());
        RetryExecutor.Result blocked = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(CIRCUIT_OPEN, blocked.outcome());
        assertEquals(0, blocked.attempts());
        assertTrue(blocked.history().isEmpty());
        assertNull(blocked.statusCode());
        assertNull(blocked.exception());
        assertNull(blocked.body());
        assertEquals("Not sent", RetryReport.responseLabel(blocked.statusCode(), blocked.exception()));
        assertEquals(2, calls.get());

        time.advance(100);
        assertEquals(SUCCESS, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(CLOSED, breaker.state());
        assertEquals(3, calls.get());
    }

    @Test
    void breakerRejectionDoesNotSpendAvailableRetryToken() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0, 1);
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request -> {
            calls.incrementAndGet();
            return TestResponse.of(request, 503, null);
        }, time, time, budget, breaker);

        RetryExecutor.Result result = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(CIRCUIT_OPEN, result.outcome());
        assertEquals(503, result.statusCode());
        assertEquals(1, result.attempts());
        assertEquals(1, calls.get());
        assertEquals(1.0, budget.availableTokens());
    }

    @Test
    void originalBlockedByBreakerDoesNotEarnTrafficCredit() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0.2, 1);
        assertTrue(budget.trySpendRetry());
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        breaker.tryAcquire().orElseThrow().complete(CircuitBreaker.Signal.RETRYABLE_FAILURE);
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, 200, null), time, time, budget, breaker);

        assertEquals(CIRCUIT_OPEN, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(0.0, budget.availableTokens());
        time.advance(100);
        assertEquals(SUCCESS, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(0.2, budget.availableTokens());
    }

    @Test
    void budgetDeniedHalfOpenRetryReleasesTrialWithoutCompletingIt() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0, 1);
        assertTrue(budget.trySpendRetry());
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, calls.incrementAndGet() == 1 ? 503 : 200, null),
                time, time, budget, breaker);

        RetryExecutor.Result stopped = executor.execute(REQUEST, new FixedDelayStrategy(100), POLICY);
        assertEquals(RETRY_BUDGET_EXHAUSTED, stopped.outcome());
        assertEquals(1, stopped.attempts());
        assertEquals(List.of(100L), time.sleeps());
        assertEquals(HALF_OPEN, breaker.state());
        assertEquals(SUCCESS, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(CLOSED, breaker.state());
        assertEquals(2, calls.get());
    }

    @Test
    void admittedHalfOpenRetryConsumesTokenAndClosesOnSuccess() throws Exception {
        FakeTime time = new FakeTime();
        RetryBudget budget = new RetryBudget(0.2, 1);
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        AtomicInteger calls = new AtomicInteger();
        RetryExecutor executor = new RetryExecutor(request ->
                TestResponse.of(request, calls.incrementAndGet() == 1 ? 503 : 200, null),
                time, time, budget, breaker);

        RetryExecutor.Result result = executor.execute(REQUEST, new FixedDelayStrategy(100), POLICY);
        assertEquals(SUCCESS, result.outcome());
        assertEquals(2, result.attempts());
        assertEquals(0.0, budget.availableTokens());
        assertEquals(CLOSED, breaker.state());
        assertEquals(List.of(100L), time.sleeps());
    }

    @Test
    void connectionFailureContributesToBreakerAndPreservesException() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        IOException failure = new IOException("connection lost");
        RetryExecutor executor = new RetryExecutor(request -> { throw failure; },
                time, time, null, breaker);

        RetryExecutor.Result result = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(CIRCUIT_OPEN, result.outcome());
        assertSame(failure, result.exception());
        assertEquals(1, result.attempts());
    }

    @Test
    void breakerCountsRetryableStatusEvenWhenRequestCannotBeRetried() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        RetryExecutor executor = new RetryExecutor(request -> TestResponse.of(request, 503, null),
                time, time, null, breaker);
        HttpRequest post = HttpRequest.newBuilder(REQUEST.uri())
                .POST(HttpRequest.BodyPublishers.noBody()).build();

        assertEquals(NON_RETRYABLE_FAILURE, executor.execute(post, IMMEDIATE, POLICY).outcome());
        assertEquals(OPEN, breaker.state());
        assertEquals(CIRCUIT_OPEN, executor.execute(REQUEST, IMMEDIATE, POLICY).outcome());
    }

    @Test
    void nonRetryableHalfOpenResponseClosesBreakerButDoesNotSucceedClient() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        breaker.tryAcquire().orElseThrow().complete(CircuitBreaker.Signal.RETRYABLE_FAILURE);
        time.advance(100);
        RetryExecutor executor = new RetryExecutor(request -> TestResponse.of(request, 404, null),
                time, time, null, breaker);

        RetryExecutor.Result response = executor.execute(REQUEST, IMMEDIATE, POLICY);
        assertEquals(NON_RETRYABLE_FAILURE, response.outcome());
        assertEquals(1, response.attempts());
        assertEquals(404, response.statusCode());
        assertEquals(CLOSED, breaker.state());
    }

    @Test
    void interruptedTrialRestoresInterruptAndAllowsAnotherTrial() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(100, 1, 100), time);
        breaker.tryAcquire().orElseThrow().complete(CircuitBreaker.Signal.RETRYABLE_FAILURE);
        time.advance(100);
        RetryExecutor interrupted = new RetryExecutor(request -> {
            throw new InterruptedException("cancelled");
        }, time, time, null, breaker);
        try {
            assertThrows(InterruptedException.class, () -> interrupted.execute(REQUEST, IMMEDIATE, POLICY));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }

        assertEquals(HALF_OPEN, breaker.state());
        RetryExecutor recovered = new RetryExecutor(request ->
                TestResponse.of(request, 200, null), time, time, null, breaker);
        assertEquals(SUCCESS, recovered.execute(REQUEST, IMMEDIATE, POLICY).outcome());
        assertEquals(CLOSED, breaker.state());
    }
}
