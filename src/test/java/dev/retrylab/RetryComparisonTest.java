package dev.retrylab;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.List;

import static dev.retrylab.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class RetryComparisonTest {
    @Test
    void comparesStrategiesUnderSameFailurePattern() throws Exception {
        FakeTime time = new FakeTime();
        try (HttpClient client = HttpClient.newHttpClient()) {
            RetryExecutor executor = new RetryExecutor(client, time, time);
            RetryExecutor.Result none = RetryComparison.runScenario(
                    executor, new FixedDelayStrategy(0), new RetryPolicy(1, 30_000), 2);
            RetryExecutor.Result fixed = RetryComparison.runScenario(
                    executor, new FixedDelayStrategy(1), new RetryPolicy(3, 30_000), 2);
            RetryExecutor.Result exponential = RetryComparison.runScenario(
                    executor, new ExponentialBackoffStrategy(1),
                    new RetryPolicy(3, 30_000), 2);

            assertEquals(503, none.statusCode());
            assertEquals(RETRIES_EXHAUSTED, none.outcome());
            assertEquals(1, none.attempts());

            assertEquals(200, fixed.statusCode());
            assertEquals(3, fixed.attempts());
            assertEquals(SUCCESS, fixed.outcome());
            assertEquals(200, exponential.statusCode());
            assertEquals(3, exponential.attempts());
            assertEquals(SUCCESS, exponential.outcome());

            assertEquals(List.of(
                    new RetryExecutor.Attempt(1, 503, null, 0, null),
                    new RetryExecutor.Attempt(2, 503, null, 1, null),
                    new RetryExecutor.Attempt(3, 200, null, 1, null)
            ), fixed.history());
            assertEquals(List.of(
                    new RetryExecutor.Attempt(1, 503, null, 0, null),
                    new RetryExecutor.Attempt(2, 503, null, 1, null),
                    new RetryExecutor.Attempt(3, 200, null, 2, null)
            ), exponential.history());
            assertEquals(2, fixed.elapsedMillis());
            assertEquals(3, exponential.elapsedMillis());
        }
    }

    @Test
    void eachScenarioStartsWithFreshFailureCounter() throws Exception {
        FakeTime time = new FakeTime();
        try (HttpClient client = HttpClient.newHttpClient()) {
            RetryExecutor executor = new RetryExecutor(client, time, time);
            RetryPolicy policy = new RetryPolicy(2, 30_000);
            RetryExecutor.Result first = RetryComparison.runScenario(
                    executor, new FixedDelayStrategy(0), policy, 1);
            RetryExecutor.Result second = RetryComparison.runScenario(
                    executor, new FixedDelayStrategy(0), policy, 1);

            assertEquals(200, first.statusCode());
            assertEquals(2, first.attempts());
            assertEquals(200, second.statusCode());
            assertEquals(2, second.attempts());
            assertEquals(first.history(), second.history());
        }
    }

    @Test
    void succeedsImmediatelyWhenNoFailuresAreConfigured() throws Exception {
        FakeTime time = new FakeTime();
        try (HttpClient client = HttpClient.newHttpClient()) {
            RetryExecutor executor = new RetryExecutor(client, time, time);
            RetryExecutor.Result result = RetryComparison.runScenario(
                    executor, new ExponentialBackoffStrategy(1),
                    new RetryPolicy(3, 30_000), 0);

            assertEquals(200, result.statusCode());
            assertEquals(1, result.attempts());
            assertEquals(List.of(new RetryExecutor.Attempt(1, 200, null, 0, null)),
                    result.history());
            assertTrue(time.sleeps().isEmpty());
        }
    }
}
