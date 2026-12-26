package dev.retrylab.time;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** A shared test clock that advances on demand instead of blocking the calling thread. */
public final class FakeTime implements Clock, Sleeper {
    /** Origin for absolute Retry-After dates. */
    public static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private long elapsedMillis;
    private final List<Long> sleeps = new ArrayList<>();

    /** {@inheritDoc} */
    @Override
    public synchronized Instant now() {
        return START.plusMillis(elapsedMillis);
    }

    /** {@inheritDoc} */
    @Override
    public synchronized long nanoTime() {
        return TimeUnit.MILLISECONDS.toNanos(elapsedMillis);
    }

    /** {@inheritDoc} */
    @Override
    public synchronized void sleep(long millis) {
        sleeps.add(millis);
        advance(millis);
    }

    /**
     * Moves time forward without recording a retry delay.
     * @param millis elapsed milliseconds
     */
    public synchronized void advance(long millis) {
        elapsedMillis += millis;
    }

    /** @return an immutable snapshot of recorded waits in milliseconds */
    public synchronized List<Long> sleeps() {
        return List.copyOf(sleeps);
    }
}
