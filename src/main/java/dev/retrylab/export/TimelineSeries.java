package dev.retrylab.export;

import dev.retrylab.simulation.LoadSimulation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

/** Median received requests at each bucket, including zero for absent observations. */
record TimelineSeries(LoadSimulation.Strategy strategy, List<Point> points) {
    record Point(long bucketIndex, double received) {
    }

    TimelineSeries {
        points = List.copyOf(points);
    }

    static TimelineSeries median(LoadSimulation.StrategySummary summary, long lastBucket) {
        int runs = summary.runs().size();
        TreeMap<Long, long[]> counts = new TreeMap<>();
        for (int i = 0; i < runs; i++) {
            for (var b : summary.runs().get(i).buckets()) {
                counts.computeIfAbsent(b.index(), ignored -> new long[runs])[i] = b.received();
            }
        }

        // Keep zero-valued endpoints and neighbors so a long empty interval draws flat
        // at zero instead of connecting two distant nonzero buckets diagonally.
        List<Long> observed = List.copyOf(counts.keySet());
        counts.putIfAbsent(0L, new long[runs]);
        counts.putIfAbsent(lastBucket, new long[runs]);
        for (long index : observed) {
            if (index > 0) {
                counts.putIfAbsent(index - 1, new long[runs]);
            }
            if (index < lastBucket) {
                counts.putIfAbsent(index + 1, new long[runs]);
            }
        }

        List<Point> points = new ArrayList<>();
        counts.forEach((index, values) -> {
            Arrays.sort(values);
            int mid = values.length / 2;
            double median = values.length % 2 == 1 ? values[mid]
                    : values[mid - 1] / 2.0 + values[mid] / 2.0;
            points.add(new Point(index, median));
        });
        return new TimelineSeries(summary.strategy(), points);
    }
}
