package dev.retrylab;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class FakeTime implements Clock, Sleeper {
    static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private long elapsedMillis;
    private final List<Long> sleeps = new ArrayList<>();

    @Override
    public synchronized Instant now() {
        return START.plusMillis(elapsedMillis);
    }

    @Override
    public synchronized long nanoTime() {
        return TimeUnit.MILLISECONDS.toNanos(elapsedMillis);
    }

    @Override
    public synchronized void sleep(long millis) {
        sleeps.add(millis);
        advance(millis);
    }

    synchronized void advance(long millis) {
        elapsedMillis += millis;
    }

    synchronized List<Long> sleeps() {
        return List.copyOf(sleeps);
    }
}
