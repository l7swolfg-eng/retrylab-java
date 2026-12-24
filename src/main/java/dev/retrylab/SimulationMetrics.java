package dev.retrylab;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
        long budgetPrevented,
        long breakerPrevented,
        OptionalLong successP50Millis,
        OptionalLong successP95Millis,
        OptionalLong giveUpP50Millis,
        Optional<OutageMetrics> outage,
        List<RequestBuckets.Bucket> buckets
) {
    public SimulationMetrics {
        // Preserve the exact snapshot used to calculate the run's metrics.
        buckets = List.copyOf(buckets);
    }

    public SimulationMetrics(long totalRequestsSent, long requestsReceived, long requestsRejected,
                             long peakRequestsAfterBucketZero, long allClientsFinishedMillis,
                             long successfulClients, long clientsGaveUp, long budgetPrevented,
                             long breakerPrevented, OptionalLong successP50Millis,
                             OptionalLong successP95Millis, OptionalLong giveUpP50Millis,
                             Optional<OutageMetrics> outage) {
        this(totalRequestsSent, requestsReceived, requestsRejected, peakRequestsAfterBucketZero,
                allClientsFinishedMillis, successfulClients, clientsGaveUp, budgetPrevented,
                breakerPrevented, successP50Millis, successP95Millis, giveUpP50Millis, outage, List.of());
    }

    public SimulationMetrics(long totalRequestsSent, long requestsReceived, long requestsRejected,
                             long peakRequestsAfterBucketZero, long allClientsFinishedMillis,
                             long successfulClients, long clientsGaveUp, long budgetPrevented,
                             long breakerPrevented, OptionalLong successP50Millis,
                             OptionalLong successP95Millis, OptionalLong giveUpP50Millis) {
        this(totalRequestsSent, requestsReceived, requestsRejected, peakRequestsAfterBucketZero,
                allClientsFinishedMillis, successfulClients, clientsGaveUp, budgetPrevented,
                breakerPrevented, successP50Millis, successP95Millis, giveUpP50Millis, Optional.empty());
    }

    public record ClientCompletion(int attempts, RetryExecutor.Outcome outcome,
                                   long arrivalMillis, long completionMillis) {
        public ClientCompletion(int attempts, RetryExecutor.Outcome outcome, long completionMillis) {
            this(attempts, outcome, 0, completionMillis);
        }

        public ClientCompletion {
            Objects.requireNonNull(outcome);
            if (attempts < 0 || arrivalMillis < 0 || completionMillis < arrivalMillis
                    || (attempts == 0 && outcome != RetryExecutor.Outcome.CIRCUIT_OPEN)) {
                throw new IllegalArgumentException("Invalid client completion");
            }
        }

        public long latencyMillis() {
            return completionMillis - arrivalMillis;
        }

        public boolean successful() {
            return outcome == RetryExecutor.Outcome.SUCCESS;
        }
    }

    public static SimulationMetrics from(
            List<ClientCompletion> completions, List<RequestBuckets.Bucket> buckets
    ) {
        return from(completions, buckets, null, 0);
    }

    public static SimulationMetrics from(
            List<ClientCompletion> completions, List<RequestBuckets.Bucket> buckets,
            OutageScenario outage, long receivedDuringOutage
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
                .mapToLong(ClientCompletion::latencyMillis).sorted().toArray();
        long[] failedTimes = completions.stream().filter(c -> !c.successful())
                .mapToLong(ClientCompletion::latencyMillis).sorted().toArray();

        long budgetPrevented = completions.stream()
                .filter(c -> c.outcome() == RetryExecutor.Outcome.RETRY_BUDGET_EXHAUSTED).count();
        long breakerPrevented = completions.stream()
                .filter(c -> c.outcome() == RetryExecutor.Outcome.CIRCUIT_OPEN).count();

        return new SimulationMetrics(totalSent, received, rejected, peak, allFinished,
                successfulTimes.length, failedTimes.length, budgetPrevented, breakerPrevented,
                percentile(successfulTimes, 50), percentile(successfulTimes, 95),
                percentile(failedTimes, 50),
                outage == null ? Optional.empty()
                        : Optional.of(OutageMetrics.from(completions, outage, receivedDuringOutage)), buckets);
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
