package dev.retrylab.time;

import java.time.Instant;

/** Provides wall time for HTTP dates and monotonic time for elapsed durations. */
public interface Clock {
    /**
     * Reads wall time for date-based Retry-After values.
     * @return the current instant
     */
    Instant now();

    /**
     * Samples a monotonic source for measuring durations.
     * @return a nanosecond reading with an arbitrary origin
     */
    long nanoTime();

    /**
     * Pairs the system wall clock with the monotonic timer.
     * @return a clock backed by the JVM
     */
    static Clock system() {
        return new Clock() {
            /** {@inheritDoc} */
            @Override
            public Instant now() {
                return Instant.now();
            }

            /** {@inheritDoc} */
            @Override
            public long nanoTime() {
                return System.nanoTime();
            }
        };
    }
}
