package dev.retrylab.simulation;

import dev.retrylab.time.RunTimeline;
import dev.retrylab.time.Sleeper;

import java.util.concurrent.TimeUnit;

/**
 * Fixed-rate, absolute-deadline arrivals in the interval [0, duration).
 * @param ratePerSecond original clients scheduled per second
 * @param durationMillis traffic duration in milliseconds
 */
public record ArrivalSchedule(int ratePerSecond, long durationMillis) {
    /**
     * Validates an arrival stream that fits the supported client count.
     * @param ratePerSecond logical clients offered per second
     * @param durationMillis length of the arrival interval in milliseconds
     * @throws IllegalArgumentException if rate, duration or computed client count is out of range
     */
    public ArrivalSchedule {
        if (ratePerSecond < 1 || durationMillis < 1
                || durationMillis > Long.MAX_VALUE / 1_000_000) {
            throw new IllegalArgumentException("Rate and duration must be positive and representable");
        }

        try {
            long product = Math.multiplyExact((long) ratePerSecond, durationMillis);
            if ((product - 1) / 1000 + 1 > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Too many scheduled clients");
            }
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Too many scheduled clients", e);
        }
    }

    /**
     * Counts arrivals scheduled before the end of the traffic interval.
     * @return the number of logical clients
     */
    public int clientCount() {
        long product = (long) ratePerSecond * durationMillis;
        return (int) ((product - 1) / 1000 + 1);
    }

    long offsetNanos(int index) {
        if (index < 0 || index >= clientCount()) {
            throw new IllegalArgumentException("Arrival index out of range");
        }
        return index * 1_000_000_000L / ratePerSecond;
    }

    long offsetMillis(int index) {
        return TimeUnit.NANOSECONDS.toMillis(offsetNanos(index));
    }

    void awaitArrival(int index, RunTimeline timeline, Sleeper sleeper)
            throws InterruptedException {
        long deadline = offsetNanos(index);
        long remaining;
        // Absolute deadlines prevent earlier work or oversleep from causing drift.
        while ((remaining = deadline - timeline.elapsedNanos()) > 0) {
            long millis = remaining / 1_000_000 + (remaining % 1_000_000 == 0 ? 0 : 1);
            sleeper.sleep(millis);
        }
    }
}
