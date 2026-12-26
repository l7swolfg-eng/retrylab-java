package dev.retrylab.protection;

import dev.retrylab.time.Clock;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Count-based sliding window and a single half-open trial per circuit epoch. */
public final class CircuitBreaker {
    static final double DEFAULT_FAILURE_RATE_PERCENT = 50;
    static final int DEFAULT_WINDOW_SIZE = 20;
    static final long DEFAULT_COOLDOWN_MILLIS = 2_000;

    /**
     * Defines the failure percentage, count window and open interval shared by callers.
     * @param failureRatePercent threshold for opening the circuit, as a percentage
     * @param windowSize completed samples required before opening
     * @param cooldownMillis minimum open interval in milliseconds
     */
    public record Config(double failureRatePercent, int windowSize, long cooldownMillis) {
        Config(long cooldownMillis) {
            this(DEFAULT_FAILURE_RATE_PERCENT, DEFAULT_WINDOW_SIZE, cooldownMillis);
        }

        /**
         * Validates the rolling sample size, failure threshold and open duration.
         * @param failureRatePercent percentage of failures needed to open a full window
         * @param windowSize completed samples in the sliding window
         * @param cooldownMillis wait in milliseconds before a trial
         * @throws IllegalArgumentException if the threshold, window size or cooldown is out of range
         */
        public Config {
            if (!Double.isFinite(failureRatePercent) || failureRatePercent <= 0
                    || failureRatePercent > 100) {
                throw new IllegalArgumentException("Breaker failure rate must be in (0, 100]");
            }
            if (windowSize < 1 || cooldownMillis < 0) {
                throw new IllegalArgumentException("Breaker window must be positive and cooldown non-negative");
            }
        }
    }

    /** Identifies normal admission, cooldown or a single recovery probe. */
    public enum State {
        /** Admit calls and collect health samples. */
        CLOSED,
        /** Reject calls during cooldown. */
        OPEN,
        /** Allow at most one probe to test recovery. */
        HALF_OPEN
    }

    /** Classifies a completed request for the circuit failure window. */
    public enum Signal {
        /** The request succeeded. */
        SUCCESS,
        /** The send failed with a transient status or I/O error. */
        RETRYABLE_FAILURE,
        /** The response is not a transient service failure. */
        NON_RETRYABLE_FAILURE
    }

    /** Reserves one send in a circuit generation until completion or cancellation. */
    public final class Permit implements AutoCloseable {
        private final long generation;
        private final boolean trial;
        private boolean completed;

        private Permit(long generation, boolean trial) {
            this.generation = generation;
            this.trial = trial;
        }

        /**
         * Records one completed outcome unless its circuit generation has expired.
         * @param signal health classification for the admitted call
         */
        public void complete(Signal signal) {
            finish(this, Objects.requireNonNull(signal));
        }

        /** Releases an unfinished trial without adding a failure sample. */
        @Override
        public void close() {
            // An interrupted or budget-denied call is not a completed sample.
            finish(this, null);
        }
    }

    private final Config config;
    private final Clock clock;
    private final long cooldownNanos;
    private final Deque<Boolean> window = new ArrayDeque<>();
    private State state = State.CLOSED;
    private int failures;
    private long openedAt;
    private long generation;
    private Permit activeTrial;

    CircuitBreaker(Clock clock) {
        this(new Config(DEFAULT_COOLDOWN_MILLIS), clock);
    }

    /**
     * Starts with a closed circuit and an empty window of health samples.
     * @param config window threshold and cooldown
     * @param clock source of elapsed time
     */
    public CircuitBreaker(Config config, Clock clock) {
        this.config = Objects.requireNonNull(config);
        this.clock = Objects.requireNonNull(clock);
        this.cooldownNanos = TimeUnit.MILLISECONDS.toNanos(config.cooldownMillis());
    }

    /**
     * Applies any elapsed cooldown before inspecting the circuit.
     * @return the current admission state
     */
    public synchronized State state() {
        refreshState();
        return state;
    }

    /**
     * Checks admission and atomically reserves the only half-open trial.
     * @return a permit, or empty when admission is blocked
     */
    public synchronized Optional<Permit> tryAcquire() {
        refreshState();
        if (state == State.OPEN) {
            return Optional.empty();
        }
        if (state == State.CLOSED) {
            return Optional.of(new Permit(generation, false));
        }
        if (activeTrial != null) {
            return Optional.empty();
        }

        // The lock makes the half-open test-and-reserve operation atomic.
        activeTrial = new Permit(generation, true);
        return Optional.of(activeTrial);
    }

    private void refreshState() {
        if (state == State.OPEN && clock.nanoTime() - openedAt >= cooldownNanos) {
            state = State.HALF_OPEN;
        }
    }

    private synchronized void finish(Permit permit, Signal signal) {
        if (permit.completed) {
            return;
        }
        permit.completed = true;

        // Late completions from an earlier closed epoch cannot affect a new circuit.
        if (permit.generation != generation) {
            return;
        }

        if (permit.trial) {
            if (state != State.HALF_OPEN || activeTrial != permit) {
                return;
            }
            activeTrial = null;
            // Any non-retryable response proves the service is responding again.
            if (signal == Signal.SUCCESS || signal == Signal.NON_RETRYABLE_FAILURE) {
                state = State.CLOSED;
                generation++;
                window.clear();
                failures = 0;
            } else if (signal != null) {
                open();
            }
            return;
        }

        if (state != State.CLOSED || signal == null
                || signal == Signal.NON_RETRYABLE_FAILURE) {
            return;
        }
        boolean failed = signal == Signal.RETRYABLE_FAILURE;
        window.addLast(failed);
        if (failed) {
            failures++;
        }
        if (window.size() > config.windowSize() && window.removeFirst()) {
            failures--;
        }

        if (window.size() == config.windowSize()
                && failures * 100.0 >= config.failureRatePercent() * config.windowSize()) {
            open();
        }
    }

    private void open() {
        state = State.OPEN;
        openedAt = clock.nanoTime();
        generation++;
        activeTrial = null;
    }
}
