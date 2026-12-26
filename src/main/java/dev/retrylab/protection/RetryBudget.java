package dev.retrylab.protection;

import java.math.BigDecimal;
import java.util.Objects;

/** Shared retry credits earned by original requests, not by retry attempts. */
public final class RetryBudget {
    /** Starting credits when the command only specifies a ratio. */
    public static final int DEFAULT_CAPACITY = 10;

    /**
     * Sets the retry credits per original send and the maximum initial reserve.
     * @param ratio credits earned per original send
     * @param capacity maximum token balance
     */
    public record Config(double ratio, int capacity) {
        Config(double ratio) {
            this(ratio, DEFAULT_CAPACITY);
        }

        /**
         * Validates finite credit accrual and a positive reserve.
         * @param ratio credits earned by each original request
         * @param capacity maximum retry credits
         * @throws IllegalArgumentException if the ratio or capacity is invalid
         */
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

    RetryBudget(double ratio) {
        this(new Config(ratio));
    }

    /**
     * Starts a shared bucket with its full reserve of retry credits.
     * @param ratio credits earned by each original request
     * @param capacity maximum retry credits
     * @throws IllegalArgumentException if the ratio or capacity is invalid
     */
    public RetryBudget(double ratio, int capacity) {
        this(new Config(ratio, capacity));
    }

    /**
     * Starts a shared bucket with its full reserve of retry credits.
     * @param config refill ratio and maximum reserve
     */
    public RetryBudget(Config config) {
        Objects.requireNonNull(config);
        capacity = BigDecimal.valueOf(config.capacity());
        ratio = BigDecimal.valueOf(config.ratio());
        tokens = capacity;
    }

    /** Credits one admitted original request without exceeding the token limit. */
    public synchronized void onOriginalRequest() {
        // Decimal arithmetic avoids losing a retry to floating-point rounding.
        tokens = tokens.add(ratio).min(capacity);
    }

    /**
     * Atomically checks and debits one whole retry credit.
     * @return true if a retry was funded
     */
    public synchronized boolean trySpendRetry() {
        if (tokens.compareTo(BigDecimal.ONE) < 0) {
            return false;
        }
        tokens = tokens.subtract(BigDecimal.ONE);
        return true;
    }

    /**
     * Reads the current credit balance without reserving it.
     * @return the remaining tokens including fractional credit
     */
    public synchronized double availableTokens() {
        return tokens.doubleValue();
    }
}
