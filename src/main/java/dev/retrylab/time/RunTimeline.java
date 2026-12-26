package dev.retrylab.time;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** The shared monotonic origin for arrival scheduling and server observations. */
public final class RunTimeline {
    private final Clock clock;
    private volatile Long originNanos;

    /**
     * Prepares an unstarted timeline for a group of participants.
     * @param clock source of elapsed time
     */
    public RunTimeline(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    /**
     * Captures the common origin after participants are ready.
     * @throws IllegalStateException if an origin has already been recorded
     */
    public synchronized void start() {
        if (originNanos != null) {
            throw new IllegalStateException("Timeline already started");
        }
        originNanos = clock.nanoTime();
    }

    long elapsedNanos(long timestampNanos) {
        Long origin = originNanos;
        if (origin == null) {
            throw new IllegalStateException("Timeline has not started");
        }
        return timestampNanos - origin;
    }

    /**
     * Converts a previously captured timestamp to a run offset.
     * @param timestampNanos monotonic timestamp from the same clock
     * @return whole milliseconds relative to the origin
     * @throws IllegalStateException if the timeline has not started
     */
    public long elapsedMillis(long timestampNanos) {
        return TimeUnit.NANOSECONDS.toMillis(elapsedNanos(timestampNanos));
    }

    /**
     * Measures time since the shared start without rounding.
     * @return elapsed nanoseconds
     * @throws IllegalStateException if the timeline has not started
     */
    public long elapsedNanos() {
        return elapsedNanos(clock.nanoTime());
    }

    /**
     * Measures time since the shared start.
     * @return whole milliseconds relative to the origin
     * @throws IllegalStateException if the timeline has not started
     */
    public long elapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(elapsedNanos());
    }
}
