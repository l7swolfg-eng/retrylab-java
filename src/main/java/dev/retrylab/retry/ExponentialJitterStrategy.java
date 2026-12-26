package dev.retrylab.retry;

import java.util.Objects;
import java.util.Random;
import java.util.random.RandomGenerator;

/** Samples a uniform delay between zero and the capped exponential backoff. */
public class ExponentialJitterStrategy implements RetryStrategy {
    private static final long MAX_DELAY_MILLIS = 30_000;

    private final long initialDelayMillis;
    private final RandomGenerator random;

    /**
     * Sets the starting envelope for independent full-jitter samples.
     * @param initialDelayMillis starting backoff in milliseconds
     * @throws IllegalArgumentException if the initial delay is negative
     */
    public ExponentialJitterStrategy(long initialDelayMillis) {
        this(initialDelayMillis, new Random());
    }

    /**
     * Uses a caller-supplied random source for repeatable backoff samples.
     * @param initialDelayMillis starting backoff in milliseconds
     * @param random random source for uniform sampling
     * @throws IllegalArgumentException if the initial delay is negative
     */
    public ExponentialJitterStrategy(long initialDelayMillis, RandomGenerator random) {
        if (initialDelayMillis < 0) {
            throw new IllegalArgumentException("Initial delay cannot be negative");
        }
        this.initialDelayMillis = initialDelayMillis;
        this.random = Objects.requireNonNull(random);
    }

    /**
     * Samples uniformly from zero through the capped exponential bound.
     * @param retryNumber one-based retry index after the original send
     * @return the selected delay in milliseconds
     * @throws IllegalArgumentException if the retry number is below one
     */
    @Override
    public long delayMillis(int retryNumber) {
        if (retryNumber < 1) {
            throw new IllegalArgumentException("Retry number must be at least 1");
        }

        long maxDelay = Math.min(initialDelayMillis, MAX_DELAY_MILLIS);
        if (maxDelay == 0) {
            return 0;
        }

        for (int i = 1; i < retryNumber && maxDelay < MAX_DELAY_MILLIS; i++) {
            maxDelay = Math.min(maxDelay * 2, MAX_DELAY_MILLIS);
        }

        // Injecting the generator makes full-jitter experiments reproducible.
        return random.nextLong(maxDelay + 1);
    }
}
