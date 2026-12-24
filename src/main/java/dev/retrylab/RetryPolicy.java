package dev.retrylab;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.Objects;

public record RetryPolicy(
        int maxAttempts,
        long maxDelayMillis,
        boolean allowNonIdempotent
) {
    public static final long DEFAULT_MAX_DELAY_MILLIS = 30_000;

    public RetryPolicy(int maxAttempts, long maxDelayMillis) {
        this(maxAttempts, maxDelayMillis, false);
    }

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("Max attempts must be at least 1");
        }
        if (maxDelayMillis < 0) {
            throw new IllegalArgumentException("Max delay cannot be negative");
        }
    }

    // Return a new policy so opting in cannot change a shared default policy.
    public RetryPolicy allowNonIdempotent(boolean allow) {
        return new RetryPolicy(maxAttempts, maxDelayMillis, allow);
    }

    public boolean isRetryable(HttpRequest request, int statusCode) {
        return isRetryableStatus(statusCode) && permitsRetry(request);
    }

    static boolean isRetryableStatus(int statusCode) {
        return switch (statusCode) {
            case 429, 502, 503, 504 -> true;
            default -> false;
        };
    }

    public boolean isRetryable(HttpRequest request, IOException exception) {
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

    public boolean hasAttemptsRemaining(int attempts) {
        return attempts < maxAttempts;
    }

    public long delayMillis(long strategyDelay, String retryAfter, Instant now) {
        if (strategyDelay < 0) {
            throw new IllegalArgumentException("Strategy delay cannot be negative");
        }

        return Math.min(maxDelayMillis,
                Math.max(strategyDelay, RetryAfter.delayMillis(retryAfter, now)));
    }
}
