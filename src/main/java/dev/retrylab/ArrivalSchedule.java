package dev.retrylab;

import java.util.concurrent.TimeUnit;

/** Fixed-rate, absolute-deadline arrivals in the interval [0, duration). */
public record ArrivalSchedule(int ratePerSecond, long durationMillis) {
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

    public int clientCount() {
        long product = (long) ratePerSecond * durationMillis;
        return (int) ((product - 1) / 1000 + 1);
    }

    public long offsetNanos(int index) {
        if (index < 0 || index >= clientCount()) {
            throw new IllegalArgumentException("Arrival index out of range");
        }
        return index * 1_000_000_000L / ratePerSecond;
    }

    public long offsetMillis(int index) {
        return TimeUnit.NANOSECONDS.toMillis(offsetNanos(index));
    }

    public void awaitArrival(int index, RunTimeline timeline, Sleeper sleeper)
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
