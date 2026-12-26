package dev.retrylab;

import dev.retrylab.retry.ExponentialBackoffStrategy;
import dev.retrylab.retry.ExponentialJitterStrategy;
import dev.retrylab.retry.FixedDelayStrategy;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Random;

import static dev.retrylab.retry.RetryExecutor.Outcome.*;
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

    @Test
    void jitterWorksWithRetryComparison() throws Exception {
        FakeTime time = new FakeTime();
        try (HttpClient client = HttpClient.newHttpClient()) {
            RetryExecutor.Result result = RetryComparison.runScenario(
                    new RetryExecutor(client, time, time),
                    new ExponentialJitterStrategy(10, new Random(8)),
                    new RetryPolicy(3, 30_000), 2);

            assertEquals(200, result.statusCode());
            assertEquals(3, result.attempts());
            List<RetryExecutor.Attempt> history = result.history();
            assertEquals(3, history.size());
            assertEquals(503, history.get(0).statusCode());
            assertEquals(503, history.get(1).statusCode());
            assertEquals(200, history.get(2).statusCode());

            assertEquals(0, history.get(0).delayBeforeMillis());
            assertTrue(history.get(1).delayBeforeMillis() >= 0);
            assertTrue(history.get(1).delayBeforeMillis() <= 10);
            assertTrue(history.get(2).delayBeforeMillis() >= 0);
            assertTrue(history.get(2).delayBeforeMillis() <= 20);

            ExponentialJitterStrategy expected = new ExponentialJitterStrategy(10, new Random(8));
            assertEquals(expected.delayMillis(1), history.get(1).delayBeforeMillis());
            assertEquals(expected.delayMillis(2), history.get(2).delayBeforeMillis());
            assertEquals(history.get(1).delayBeforeMillis() + history.get(2).delayBeforeMillis(),
                    result.elapsedMillis());
        }
    }
}
