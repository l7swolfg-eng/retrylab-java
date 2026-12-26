package dev.retrylab.retry;

/** Schedules the same delay before each retry. */
public class FixedDelayStrategy implements RetryStrategy {

    private final long delayMillis;

    /**
     * Sets a constant delay for all retry numbers.
     * @param delayMillis fixed wait in milliseconds
     * @throws IllegalArgumentException if the delay is negative
     */
    public FixedDelayStrategy(long delayMillis) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("Delay cannot be negative");
        }

        this.delayMillis = delayMillis;
    }

    /**
     * Applies the configured wait without increasing it.
     * @param retryNumber one-based retry index after the original send
     * @return the fixed delay in milliseconds
     * @throws IllegalArgumentException if the retry number is below one
     */
    @Override
    public long delayMillis(int retryNumber) {
        if (retryNumber < 1) {
            throw new IllegalArgumentException("Invalid retry number");
        }

        return delayMillis;
    }
}
