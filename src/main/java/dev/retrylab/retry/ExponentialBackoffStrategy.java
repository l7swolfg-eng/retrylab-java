package dev.retrylab.retry;

/** Doubles the initial delay for successive retries up to a 30-second ceiling. */
public class ExponentialBackoffStrategy implements RetryStrategy {

    private static final long MAX_DELAY_MILLIS = 30_000;

    private final long initialDelayMillis;

    /**
     * Sets the first delay before exponential growth.
     * @param initialDelayMillis starting backoff in milliseconds
     * @throws IllegalArgumentException if the initial delay is negative
     */
    public ExponentialBackoffStrategy(long initialDelayMillis) {
        if (initialDelayMillis < 0) {
            throw new IllegalArgumentException("Delay cannot be negative");
        }

        this.initialDelayMillis = initialDelayMillis;
    }

    /**
     * Doubles the first delay for each further retry up to 30 seconds.
     * @param retryNumber one-based retry index after the original send
     * @return the capped delay in milliseconds
     * @throws IllegalArgumentException if the retry number is below one
     */
    @Override
    public long delayMillis(int retryNumber) {
        if (retryNumber < 1) {
            throw new IllegalArgumentException("Invalid retry number");
        }

        long delay = Math.min(initialDelayMillis, MAX_DELAY_MILLIS);

        for (int i = 1; i < retryNumber; i++) {
            delay = Math.min(delay * 2, MAX_DELAY_MILLIS);
        }

        return delay;
    }
}
