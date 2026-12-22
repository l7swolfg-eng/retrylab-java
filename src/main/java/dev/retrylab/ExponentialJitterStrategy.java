package dev.retrylab;

import java.util.Objects;
import java.util.Random;
import java.util.random.RandomGenerator;

public class ExponentialJitterStrategy implements RetryStrategy {
    private static final long MAX_DELAY_MILLIS = 30_000;

    private final long initialDelayMillis;
    private final RandomGenerator random;

    public ExponentialJitterStrategy(long initialDelayMillis) {
        this(initialDelayMillis, new Random());
    }

    public ExponentialJitterStrategy(long initialDelayMillis, RandomGenerator random) {
        if (initialDelayMillis < 0) {
            throw new IllegalArgumentException("Initial delay cannot be negative");
        }
        this.initialDelayMillis = initialDelayMillis;
        this.random = Objects.requireNonNull(random);
    }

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
