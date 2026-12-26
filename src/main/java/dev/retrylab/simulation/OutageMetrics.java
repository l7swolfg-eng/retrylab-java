package dev.retrylab.simulation;

import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.RequestBuckets;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.TreeMap;

/**
 * Outage-specific measurements based on offered client arrivals and actual server receipts.
 * @param requestsReceivedDuringOutage server receipts during failure
 * @param originalArrivalsDuringOutage offered originals including blocked clients
 * @param beforeSuccessRate success fraction before the outage
 * @param duringSuccessRate success fraction in the outage
 * @param afterSuccessRate success fraction after the outage
 * @param recoveryMillis delay to recovery from outage end, absent if not recovered
 */
public record OutageMetrics(
        long requestsReceivedDuringOutage,
        long originalArrivalsDuringOutage,
        OptionalDouble beforeSuccessRate,
        OptionalDouble duringSuccessRate,
        OptionalDouble afterSuccessRate,
        OptionalLong recoveryMillis
) {
    private static final int RECOVERY_BUCKETS = 3;
    private static final int RECOVERY_PERCENT = 95;

    private static final class Counts {
        long total;
        long successes;

        void add(boolean successful) {
            total++;
            if (successful) {
                successes++;
            }
        }

        OptionalDouble rate() {
            return total == 0 ? OptionalDouble.empty()
                    : OptionalDouble.of((double) successes / total);
        }
    }

    /**
     * Normalizes server receipts by scheduled originals, including blocked clients.
     * @return the ratio, or empty when there were no originals
     */
    public OptionalDouble retryAmplification() {
        return originalArrivalsDuringOutage == 0 ? OptionalDouble.empty()
                : OptionalDouble.of((double) requestsReceivedDuringOutage / originalArrivalsDuringOutage);
    }

    static OutageMetrics from(List<SimulationMetrics.ClientCompletion> completions,
                                     OutageScenario scenario, long receivedDuringOutage) {
        Counts before = new Counts();
        Counts during = new Counts();
        Counts after = new Counts();
        TreeMap<Long, Counts> recoveryBuckets = new TreeMap<>();
        OutageWindow window = scenario.window();
        long bucketMillis = RequestBuckets.BUCKET_MILLIS;

        for (SimulationMetrics.ClientCompletion client : completions) {
            long arrival = client.arrivalMillis();
            if (arrival < window.startMillis()) {
                before.add(client.successful());
            } else if (window.contains(arrival)) {
                during.add(client.successful());
            } else {
                after.add(client.successful());
                long index = arrival / bucketMillis;
                long bucketStart = index * bucketMillis;
                long bucketEnd = bucketStart + bucketMillis;
                // Only complete post-outage arrival buckets are eligible for recovery.
                if (bucketStart >= window.endMillis()
                        && bucketEnd <= scenario.schedule().durationMillis()) {
                    recoveryBuckets.computeIfAbsent(index, ignored -> new Counts())
                            .add(client.successful());
                }
            }
        }

        return new OutageMetrics(receivedDuringOutage, during.total,
                before.rate(), during.rate(), after.rate(),
                recoveryTime(recoveryBuckets, window.endMillis()));
    }

    private static OptionalLong recoveryTime(TreeMap<Long, Counts> buckets, long outageEnd) {
        for (Map.Entry<Long, Counts> entry : buckets.entrySet()) {
            long lastIndex = entry.getKey();
            long successes = 0;
            long total = 0;
            for (int offset = 0; offset < RECOVERY_BUCKETS; offset++) {
                Counts counts = buckets.get(lastIndex - offset);
                if (counts == null) {
                    total = 0;
                    break;
                }
                successes += counts.successes;
                total += counts.total;
            }
            if (total > 0 && successes * 100 >= total * RECOVERY_PERCENT) {
                // Report the end of the first qualifying three-bucket window.
                return OptionalLong.of((lastIndex + 1) * RequestBuckets.BUCKET_MILLIS - outageEnd);
            }
        }
        return OptionalLong.empty();
    }
}
