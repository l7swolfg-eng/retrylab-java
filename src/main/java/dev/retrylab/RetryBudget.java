package dev.retrylab;

import java.math.BigDecimal;
import java.util.Objects;

/** Shared retry credits earned by original requests, not by retry attempts. */
public final class RetryBudget {
    public static final int DEFAULT_CAPACITY = 10;

    public record Config(double ratio, int capacity) {
        public Config(double ratio) {
            this(ratio, DEFAULT_CAPACITY);
        }

        public Config {
            if (!Double.isFinite(ratio) || ratio < 0 || ratio > 1) {
                throw new IllegalArgumentException("Budget ratio must be between 0 and 1");
            }
            if (capacity < 1) {
                throw new IllegalArgumentException("Budget capacity must be positive");
            }
        }
    }

    private final BigDecimal capacity;
    private final BigDecimal ratio;
    private BigDecimal tokens;

    public RetryBudget(double ratio) {
        this(new Config(ratio));
    }

    public RetryBudget(double ratio, int capacity) {
        this(new Config(ratio, capacity));
    }

    public RetryBudget(Config config) {
        Objects.requireNonNull(config);
        capacity = BigDecimal.valueOf(config.capacity());
        ratio = BigDecimal.valueOf(config.ratio());
        tokens = capacity;
    }

    public synchronized void onOriginalRequest() {
        // Decimal arithmetic avoids losing a retry to floating-point rounding.
        tokens = tokens.add(ratio).min(capacity);
    }

    public synchronized boolean trySpendRetry() {
        if (tokens.compareTo(BigDecimal.ONE) < 0) {
            return false;
        }
        tokens = tokens.subtract(BigDecimal.ONE);
        return true;
    }

    public synchronized double availableTokens() {
        return tokens.doubleValue();
    }
}
