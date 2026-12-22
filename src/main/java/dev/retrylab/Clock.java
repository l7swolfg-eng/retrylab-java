package dev.retrylab;

import java.time.Instant;

/** Provides wall time for HTTP dates and monotonic time for elapsed durations. */
public interface Clock {
    Instant now();

    long nanoTime();

    static Clock system() {
        return new Clock() {
            @Override
            public Instant now() {
                return Instant.now();
            }

            @Override
            public long nanoTime() {
                return System.nanoTime();
            }
        };
    }
}
