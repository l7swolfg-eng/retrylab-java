package dev.retrylab;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** A time series of simulated requests, grouped by arrival time. */
public final class RequestBuckets {
    public static final long BUCKET_MILLIS = 100;

    public record Bucket(long index, long received, long rejected) {
    }

    private static final class Counts {
        long received;
        long rejected;
    }

    private final Clock clock;
    private final RunTimeline timeline;
    private final TreeMap<Long, Counts> buckets = new TreeMap<>();

    public RequestBuckets(Clock clock) {
        this(clock, startedTimeline(clock));
    }

    RequestBuckets(Clock clock, RunTimeline timeline) {
        this.clock = Objects.requireNonNull(clock);
        this.timeline = Objects.requireNonNull(timeline);
    }

    private static RunTimeline startedTimeline(Clock clock) {
        RunTimeline timeline = new RunTimeline(clock);
        timeline.start();
        return timeline;
    }

    public void record(boolean rejected) {
        recordAt(clock.nanoTime(), rejected);
    }

    public synchronized void recordAt(long arrivalNanos, boolean rejected) {
        long elapsedMillis = timeline.elapsedMillis(arrivalNanos);
        long index = Math.max(0, elapsedMillis) / BUCKET_MILLIS;
        Counts counts = buckets.computeIfAbsent(index, ignored -> new Counts());
        // Update both counters together so snapshots cannot observe partial arrivals.
        counts.received++;
        if (rejected) {
            counts.rejected++;
        }
    }

    public synchronized List<Bucket> snapshot() {
        List<Bucket> result = new ArrayList<>(buckets.size());
        buckets.forEach((index, counts) ->
                result.add(new Bucket(index, counts.received, counts.rejected)));
        return List.copyOf(result);
    }
}
