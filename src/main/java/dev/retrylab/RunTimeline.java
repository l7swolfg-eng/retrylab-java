package dev.retrylab;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** The shared monotonic origin for arrival scheduling and server observations. */
public final class RunTimeline {
    private final Clock clock;
    private volatile Long originNanos;

    public RunTimeline(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    public synchronized void start() {
        if (originNanos != null) {
            throw new IllegalStateException("Timeline already started");
        }
        originNanos = clock.nanoTime();
    }

    public long elapsedNanos(long timestampNanos) {
        Long origin = originNanos;
        if (origin == null) {
            throw new IllegalStateException("Timeline has not started");
        }
        return timestampNanos - origin;
    }

    public long elapsedMillis(long timestampNanos) {
        return TimeUnit.NANOSECONDS.toMillis(elapsedNanos(timestampNanos));
    }

    public long elapsedNanos() {
        return elapsedNanos(clock.nanoTime());
    }

    public long elapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(elapsedNanos());
    }
}
