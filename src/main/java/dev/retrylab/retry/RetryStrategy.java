package dev.retrylab.retry;

/** Calculates the strategy delay before applying server hints and the policy cap. */
public interface RetryStrategy {

    /**
     * Supplies the backoff before the policy applies the server hint and cap.
     * @param retryNumber one-based retry index after the original send
     * @return a non-negative duration in milliseconds
     * @throws IllegalArgumentException if the retry number is below one
     */
    long delayMillis(int retryNumber);
}
