package dev.retrylab;

import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/** Metrics for exactly one run of one strategy. */
public record SimulationMetrics(
        long totalRequestsSent,
        long requestsReceived,
        long requestsRejected,
        long peakRequestsAfterBucketZero,
        long allClientsFinishedMillis,
        long successfulClients,
        long clientsGaveUp,
        OptionalLong successP50Millis,
        OptionalLong successP95Millis,
        OptionalLong giveUpP50Millis
) {
    public record ClientCompletion(int attempts, boolean successful, long completionMillis) {
        public ClientCompletion {
            if (attempts < 1 || completionMillis < 0) {
                throw new IllegalArgumentException("Invalid client completion");
            }
        }
    }

    public static SimulationMetrics from(
            List<ClientCompletion> completions, List<RequestBuckets.Bucket> buckets
    ) {
        long totalSent = completions.stream().mapToLong(ClientCompletion::attempts).sum();
        long received = buckets.stream().mapToLong(RequestBuckets.Bucket::received).sum();
        long rejected = buckets.stream().mapToLong(RequestBuckets.Bucket::rejected).sum();
        // Exclude bucket zero only from this peak; all arrivals remain in the timeline.
        long peak = buckets.stream().filter(bucket -> bucket.index() > 0)
                .mapToLong(RequestBuckets.Bucket::received).max().orElse(0);
        long allFinished = completions.stream().mapToLong(ClientCompletion::completionMillis)
                .max().orElse(0);

        long[] successfulTimes = completions.stream().filter(ClientCompletion::successful)
                .mapToLong(ClientCompletion::completionMillis).sorted().toArray();
        long[] failedTimes = completions.stream().filter(c -> !c.successful())
                .mapToLong(ClientCompletion::completionMillis).sorted().toArray();

        return new SimulationMetrics(totalSent, received, rejected, peak, allFinished,
                successfulTimes.length, failedTimes.length,
                percentile(successfulTimes, 50), percentile(successfulTimes, 95),
                percentile(failedTimes, 50));
    }

    public OptionalDouble rejectionRate() {
        return ratio(requestsRejected, requestsReceived);
    }

    public OptionalDouble requestsPerSuccessfulClient() {
        // Include unsuccessful clients' attempts: abandoned work still consumes resources.
        return ratio(totalRequestsSent, successfulClients);
    }

    private static OptionalDouble ratio(long numerator, long denominator) {
        return denominator == 0 ? OptionalDouble.empty()
                : OptionalDouble.of((double) numerator / denominator);
    }

    private static OptionalLong percentile(long[] sorted, int percent) {
        if (sorted.length == 0) {
            return OptionalLong.empty();
        }
        // Nearest rank uses a one-based index and never interpolates client times.
        int rank = (int) ((percent * (long) sorted.length + 99) / 100);
        return OptionalLong.of(sorted[rank - 1]);
    }
}
