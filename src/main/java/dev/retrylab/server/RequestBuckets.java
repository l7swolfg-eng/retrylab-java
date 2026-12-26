package dev.retrylab.server;

import dev.retrylab.time.Clock;
import dev.retrylab.time.RunTimeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** A time series of simulated requests, grouped by arrival time. */
public final class RequestBuckets {
    /** Time resolution shared by admission counts, cohort analysis and reports. */
    public static final long BUCKET_MILLIS = 100;

    /**
     * Captures the traffic received in a single bucket relative to the run origin.
     * @param index zero-based 100 ms interval
     * @param received all arrivals in the interval
     * @param rejected arrivals refused in the interval
     */
    public record Bucket(long index, long received, long rejected) {
    }

    private static final class Counts {
        long received;
        long rejected;
    }

    private final Clock clock;
    private final RunTimeline timeline;
    private final TreeMap<Long, Counts> buckets = new TreeMap<>();

    RequestBuckets(Clock clock) {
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

    void record(boolean rejected) {
        recordAt(clock.nanoTime(), rejected);
    }

    synchronized void recordAt(long arrivalNanos, boolean rejected) {
        long elapsedMillis = timeline.elapsedMillis(arrivalNanos);
        long index = Math.max(0, elapsedMillis) / BUCKET_MILLIS;
        Counts counts = buckets.computeIfAbsent(index, ignored -> new Counts());
        // Update both counters together so snapshots cannot observe partial arrivals.
        counts.received++;
        if (rejected) {
            counts.rejected++;
        }
    }

    synchronized List<Bucket> snapshot() {
        List<Bucket> result = new ArrayList<>(buckets.size());
        buckets.forEach((index, counts) ->
                result.add(new Bucket(index, counts.received, counts.rejected)));
        return List.copyOf(result);
    }
}
