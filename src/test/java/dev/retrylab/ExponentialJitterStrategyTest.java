package dev.retrylab;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ExponentialJitterStrategyTest {
    @Test
    void delayStaysWithinExponentialBounds() {
        ExponentialJitterStrategy strategy = new ExponentialJitterStrategy(100, new Random(1));

        for (int retryNumber = 1; retryNumber <= 6; retryNumber++) {
            long maxDelay = 100L << (retryNumber - 1);
            for (int i = 0; i < 100; i++) {
                long delay = strategy.delayMillis(retryNumber);
                assertTrue(delay >= 0);
                assertTrue(delay <= maxDelay);
            }
        }
    }

    @Test
    void delayNeverExceedsThirtySecondCap() {
        ExponentialJitterStrategy strategy =
                new ExponentialJitterStrategy(10_000, new Random(2));
        int[] retryNumbers = {1, 2, 3, 10, 100};
        long[] expectedMaximums = {10_000, 20_000, 30_000, 30_000, 30_000};

        for (int i = 0; i < retryNumbers.length; i++) {
            for (int sample = 0; sample < 100; sample++) {
                long delay = strategy.delayMillis(retryNumbers[i]);
                assertTrue(delay >= 0);
                assertTrue(delay <= expectedMaximums[i]);
            }
        }
    }

    @Test
    void zeroInitialDelayAlwaysReturnsZero() {
        ExponentialJitterStrategy strategy = new ExponentialJitterStrategy(0, new Random(3));
        assertEquals(0, strategy.delayMillis(1));
        assertEquals(0, strategy.delayMillis(2));
        assertEquals(0, strategy.delayMillis(10));
        assertEquals(0, strategy.delayMillis(100));
    }

    @Test
    void rejectsNegativeInitialDelay() {
        assertThrows(IllegalArgumentException.class,
                () -> new ExponentialJitterStrategy(-1, new Random(4)));
    }

    @Test
    void rejectsInvalidRetryNumbers() {
        ExponentialJitterStrategy strategy = new ExponentialJitterStrategy(100, new Random(5));
        assertThrows(IllegalArgumentException.class, () -> strategy.delayMillis(0));
        assertThrows(IllegalArgumentException.class, () -> strategy.delayMillis(-1));
    }

    @Test
    void veryLargeInitialDelayIsCapped() {
        ExponentialJitterStrategy strategy =
                new ExponentialJitterStrategy(Long.MAX_VALUE, new Random(6));
        for (int i = 0; i < 100; i++) {
            long delay = strategy.delayMillis(5);
            assertTrue(delay >= 0);
            assertTrue(delay <= 30_000);
        }
    }

    @Test
    void sameSeedProducesIdenticalDelays() {
        ExponentialJitterStrategy first = new ExponentialJitterStrategy(100, new Random(7));
        ExponentialJitterStrategy second = new ExponentialJitterStrategy(100, new Random(7));
        for (int i = 1; i <= 30; i++) {
            assertEquals(first.delayMillis(i), second.delayMillis(i));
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
