package dev.retrylab.retry;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.Objects;

/**
 * Enforces request safety, the total attempt limit and the maximum effective delay.
 * @param maxAttempts limit including the first attempt
 * @param maxDelayMillis delay ceiling in milliseconds
 * @param allowNonIdempotent whether unsafe requests may be retried without an idempotency key
 */
public record RetryPolicy(
        int maxAttempts,
        long maxDelayMillis,
        boolean allowNonIdempotent
) {
    /** Default per-retry wait ceiling in milliseconds. */
    public static final long DEFAULT_MAX_DELAY_MILLIS = 30_000;

    /**
     * Restricts retries to idempotent operations and requests carrying a key.
     * @param maxAttempts send limit including the first attempt
     * @param maxDelayMillis maximum wait per retry, in milliseconds
     * @throws IllegalArgumentException if the attempt count is not positive or the cap is negative
     */
    public RetryPolicy(int maxAttempts, long maxDelayMillis) {
        this(maxAttempts, maxDelayMillis, false);
    }

    /**
     * Checks that at least one send is allowed and waits have a non-negative cap.
     * @param maxAttempts send limit including the first attempt
     * @param maxDelayMillis maximum wait per retry, in milliseconds
     * @param allowNonIdempotent whether to retry unsafe requests without a key
     * @throws IllegalArgumentException if the attempt count is not positive or the cap is negative
     */
    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("Max attempts must be at least 1");
        }
        if (maxDelayMillis < 0) {
            throw new IllegalArgumentException("Max delay cannot be negative");
        }
    }

    public RetryPolicy allowNonIdempotent(boolean allow) {
        return new RetryPolicy(maxAttempts, maxDelayMillis, allow);
    }

    boolean isRetryable(HttpRequest request, int statusCode) {
        return isRetryableStatus(statusCode) && permitsRetry(request);
    }

    static boolean isRetryableStatus(int statusCode) {
        return switch (statusCode) {
            case 429, 502, 503, 504 -> true;
            default -> false;
        };
    }

    boolean isRetryable(HttpRequest request, IOException exception) {
        Objects.requireNonNull(exception);
        return permitsRetry(request);
    }

    private boolean permitsRetry(HttpRequest request) {
        return switch (request.method()) {
            case "GET", "HEAD", "PUT", "DELETE", "OPTIONS", "TRACE" -> true;
            default -> allowNonIdempotent
                    || request.headers().firstValue("Idempotency-Key").isPresent();
        };
    }

    boolean hasAttemptsRemaining(int attempts) {
        return attempts < maxAttempts;
    }

    long delayMillis(long strategyDelay, String retryAfter, Instant now) {
        if (strategyDelay < 0) {
            throw new IllegalArgumentException("Strategy delay cannot be negative");
        }

        return Math.min(maxDelayMillis,
                Math.max(strategyDelay, RetryAfter.delayMillis(retryAfter, now)));
    }
}
