package dev.retrylab.simulation;

import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.server.RequestBuckets;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * Metrics for exactly one run of one strategy.
 * @param totalRequestsSent attempts sent, including retries
 * @param requestsReceived arrivals observed at the server
 * @param requestsRejected arrivals refused by the server
 * @param peakRequestsAfterBucketZero largest bucket count after the first 100 ms
 * @param allClientsFinishedMillis time to the last completion in milliseconds
 * @param successfulClients clients receiving a successful response
 * @param clientsGaveUp clients finishing unsuccessfully
 * @param budgetPrevented attempts blocked for lack of retry credit
 * @param breakerPrevented attempts denied by the circuit
 * @param successP50Millis median successful latency if defined
 * @param successP95Millis 95th percentile successful latency if defined
 * @param giveUpP50Millis median unsuccessful latency if defined
 * @param outage cohort metrics, empty for bursts
 * @param buckets immutable arrival counts in chronological order
 */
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
    /**
     * Captures the counters, latency samples and received traffic for one run.
     * @param totalRequestsSent HTTP sends including retries
     * @param requestsReceived server-observed requests
     * @param requestsRejected server rejections
     * @param peakRequestsAfterBucketZero largest receipt count outside the initial bucket
     * @param allClientsFinishedMillis time of the last completion relative to the run origin
     * @param successfulClients clients that received a successful response
     * @param clientsGaveUp clients ending without success
     * @param budgetPrevented sends denied by the retry budget
     * @param breakerPrevented sends denied by the circuit breaker
     * @param successP50Millis median success latency if defined
     * @param successP95Millis 95th percentile success latency if defined
     * @param giveUpP50Millis median unsuccessful latency if defined
     * @param outage outage observations, empty for bursts
     * @param buckets server time buckets in chronological order
     */
    public SimulationMetrics {
        // Preserve the exact snapshot used to calculate the run's metrics.
        buckets = List.copyOf(buckets);
    }

    /**
     * Captures the run totals without a server timeline.
     * @param totalRequestsSent HTTP sends including retries
     * @param requestsReceived server-observed requests
     * @param requestsRejected server rejections
     * @param peakRequestsAfterBucketZero largest receipt count outside the initial bucket
     * @param allClientsFinishedMillis time of the last completion relative to the run origin
     * @param successfulClients clients that received a successful response
     * @param clientsGaveUp clients ending without success
     * @param budgetPrevented sends denied by the retry budget
     * @param breakerPrevented sends denied by the circuit breaker
     * @param successP50Millis median success latency if defined
     * @param successP95Millis 95th percentile success latency if defined
     * @param giveUpP50Millis median unsuccessful latency if defined
     * @param outage outage observations, empty for bursts
     */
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

    /**
     * Captures burst totals without outage measurements or a timeline.
     * @param totalRequestsSent HTTP sends including retries
     * @param requestsReceived server-observed requests
     * @param requestsRejected server rejections
     * @param peakRequestsAfterBucketZero largest receipt count outside the initial bucket
     * @param allClientsFinishedMillis time of the last completion relative to the run origin
     * @param successfulClients clients that received a successful response
     * @param clientsGaveUp clients ending without success
     * @param budgetPrevented sends denied by the retry budget
     * @param breakerPrevented sends denied by the circuit breaker
     * @param successP50Millis median success latency if defined
     * @param successP95Millis 95th percentile success latency if defined
     * @param giveUpP50Millis median unsuccessful latency if defined
     */
    public SimulationMetrics(long totalRequestsSent, long requestsReceived, long requestsRejected,
                             long peakRequestsAfterBucketZero, long allClientsFinishedMillis,
                             long successfulClients, long clientsGaveUp, long budgetPrevented,
                             long breakerPrevented, OptionalLong successP50Millis,
                             OptionalLong successP95Millis, OptionalLong giveUpP50Millis) {
        this(totalRequestsSent, requestsReceived, requestsRejected, peakRequestsAfterBucketZero,
                allClientsFinishedMillis, successfulClients, clientsGaveUp, budgetPrevented,
                breakerPrevented, successP50Millis, successP95Millis, giveUpP50Millis, Optional.empty());
    }

    /**
     * Records the final outcome and scheduled and actual times of one logical request.
     * @param attempts actual sends for one logical operation
     * @param outcome terminal outcome
     * @param arrivalMillis scheduled arrival relative to start
     * @param completionMillis finish time relative to start
     */
    public record ClientCompletion(int attempts, RetryExecutor.Outcome outcome,
                                   long arrivalMillis, long completionMillis) {
        /**
         * Records a client whose original request was scheduled at time zero.
         * @param attempts actual HTTP sends including the original
         * @param outcome terminal result for this client
         * @param completionMillis finish time relative to the run origin
         * @throws IllegalArgumentException if timing or attempt counts contradict the outcome
         */
        public ClientCompletion(int attempts, RetryExecutor.Outcome outcome, long completionMillis) {
            this(attempts, outcome, 0, completionMillis);
        }

        /**
         * Rejects inconsistent counts or completion times for a logical client.
         * @param attempts actual HTTP sends including the original
         * @param outcome terminal result for this client
         * @param arrivalMillis scheduled arrival relative to the run origin
         * @param completionMillis finish time relative to the run origin
         * @throws IllegalArgumentException if timing or attempt counts contradict the outcome
         */
        public ClientCompletion {
            Objects.requireNonNull(outcome);
            if (attempts < 0 || arrivalMillis < 0 || completionMillis < arrivalMillis
                    || (attempts == 0 && outcome != RetryExecutor.Outcome.CIRCUIT_OPEN)) {
                throw new IllegalArgumentException("Invalid client completion");
            }
        }

        long latencyMillis() {
            return completionMillis - arrivalMillis;
        }

        boolean successful() {
            return outcome == RetryExecutor.Outcome.SUCCESS;
        }
    }

    /**
     * Combines client outcomes with a point-in-time snapshot of the server.
     * @param completions final outcomes of all scheduled clients
     * @param buckets server time buckets in chronological order
     * @return per-run counters and latency distributions
     */
    public static SimulationMetrics from(
            List<ClientCompletion> completions, List<RequestBuckets.Bucket> buckets
    ) {
        return from(completions, buckets, null, 0);
    }

    /**
     * Combines client outcomes with a point-in-time snapshot of the server.
     * @param completions final outcomes of all scheduled clients
     * @param buckets server time buckets in chronological order
     * @param outage outage scenario, or null for a burst
     * @param receivedDuringOutage actual server receipts in the outage window
     * @return per-run counters and latency distributions
     */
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

    /**
     * Divides rejected arrivals by all server receipts.
     * @return the fraction, or empty with no receipts
     */
    public OptionalDouble rejectionRate() {
        return ratio(requestsRejected, requestsReceived);
    }

    /**
     * Includes the cost of clients that eventually gave up.
     * @return sends per success, or empty if no client succeeded
     */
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
