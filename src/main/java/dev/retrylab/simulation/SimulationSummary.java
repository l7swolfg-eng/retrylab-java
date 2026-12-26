package dev.retrylab.simulation;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Per-metric medians across independent runs, not pooled client samples.
 * @param totalRequestsSent attempts sent, including retries
 * @param requestsReceived arrivals observed at the server
 * @param requestsRejected arrivals refused by the server
 * @param peakRequestsAfterBucketZero largest bucket count after the first 100 ms
 * @param rejectionRate rejected fraction of server receipts
 * @param requestsPerSuccessfulClient attempt cost per success including abandoned traffic
 * @param allClientsFinishedMillis time to the last completion in milliseconds
 * @param successfulClients clients receiving a successful response
 * @param clientsGaveUp clients finishing unsuccessfully
 * @param budgetPrevented attempts blocked for lack of retry credit
 * @param breakerPrevented attempts denied by the circuit
 * @param successP50Millis median successful latency if defined
 * @param successP95Millis 95th percentile successful latency if defined
 * @param giveUpP50Millis median unsuccessful latency if defined
 * @param outage cohort medians, absent for burst runs
 */
public record SimulationSummary(
        double totalRequestsSent,
        double requestsReceived,
        double requestsRejected,
        double peakRequestsAfterBucketZero,
        OptionalDouble rejectionRate,
        OptionalDouble requestsPerSuccessfulClient,
        double allClientsFinishedMillis,
        double successfulClients,
        double clientsGaveUp,
        double budgetPrevented,
        double breakerPrevented,
        OptionalDouble successP50Millis,
        OptionalDouble successP95Millis,
        OptionalDouble giveUpP50Millis,
        Optional<OutageSummary> outage
) {
    /**
     * Summarizes outage cohorts and counts runs that reached the recovery target.
     * @param requestsReceivedDuringOutage server receipts during failure
     * @param originalArrivalsDuringOutage offered originals including blocked clients
     * @param retryAmplification outage receipts per scheduled original in the window
     * @param beforeSuccessRate success fraction before the outage
     * @param duringSuccessRate success fraction in the outage
     * @param afterSuccessRate success fraction after the outage
     * @param recoveryMillis delay to recovery from outage end, absent if not recovered
     * @param recoveredRuns runs meeting the recovery target
     * @param totalRuns repetitions of this strategy
     */
    public record OutageSummary(
            double requestsReceivedDuringOutage,
            double originalArrivalsDuringOutage,
            OptionalDouble retryAmplification,
            OptionalDouble beforeSuccessRate,
            OptionalDouble duringSuccessRate,
            OptionalDouble afterSuccessRate,
            OptionalDouble recoveryMillis,
            long recoveredRuns,
            int totalRuns
    ) {
    }

    /**
     * Aggregates each metric independently, skipping absent observations.
     * @param runs independent measurements of one strategy
     * @return the per-metric medians for this strategy
     * @throws IllegalArgumentException if inputs are empty or mix bursts with outages
     * @throws IllegalArgumentException if no runs were supplied
     */
    public static SimulationSummary median(List<SimulationMetrics> runs) {
        if (runs.isEmpty()) {
            throw new IllegalArgumentException("At least one run is required");
        }

        return new SimulationSummary(
                medianOf(runs, SimulationMetrics::totalRequestsSent),
                medianOf(runs, SimulationMetrics::requestsReceived),
                medianOf(runs, SimulationMetrics::requestsRejected),
                medianOf(runs, SimulationMetrics::peakRequestsAfterBucketZero),
                ratioMedian(runs, SimulationMetrics::rejectionRate),
                ratioMedian(runs, SimulationMetrics::requestsPerSuccessfulClient),
                medianOf(runs, SimulationMetrics::allClientsFinishedMillis),
                medianOf(runs, SimulationMetrics::successfulClients),
                medianOf(runs, SimulationMetrics::clientsGaveUp),
                medianOf(runs, SimulationMetrics::budgetPrevented),
                medianOf(runs, SimulationMetrics::breakerPrevented),
                optionalMedian(runs, SimulationMetrics::successP50Millis),
                optionalMedian(runs, SimulationMetrics::successP95Millis),
                optionalMedian(runs, SimulationMetrics::giveUpP50Millis),
                summarizeOutage(runs));
    }

    private static Optional<OutageSummary> summarizeOutage(List<SimulationMetrics> runs) {
        if (runs.stream().noneMatch(run -> run.outage().isPresent())) {
            return Optional.empty();
        }
        if (runs.stream().anyMatch(run -> run.outage().isEmpty())) {
            throw new IllegalArgumentException("Cannot aggregate burst and outage runs together");
        }

        return Optional.of(new OutageSummary(
                medianOf(runs, run -> run.outage().orElseThrow().requestsReceivedDuringOutage()),
                medianOf(runs, run -> run.outage().orElseThrow().originalArrivalsDuringOutage()),
                ratioMedian(runs, run -> run.outage().orElseThrow().retryAmplification()),
                ratioMedian(runs, run -> run.outage().orElseThrow().beforeSuccessRate()),
                ratioMedian(runs, run -> run.outage().orElseThrow().duringSuccessRate()),
                ratioMedian(runs, run -> run.outage().orElseThrow().afterSuccessRate()),
                optionalMedian(runs, run -> run.outage().orElseThrow().recoveryMillis()),
                runs.stream().filter(run -> run.outage().orElseThrow().recoveryMillis().isPresent())
                        .count(), runs.size()));
    }

    private static double medianOf(List<SimulationMetrics> runs,
                                   ToLongFunction<SimulationMetrics> metric) {
        return medianOfSorted(runs.stream().mapToLong(metric).sorted().toArray());
    }

    private static OptionalDouble optionalMedian(List<SimulationMetrics> runs,
                            Function<SimulationMetrics, OptionalLong> metric) {
        long[] values = runs.stream().map(metric).flatMapToLong(OptionalLong::stream)
                .sorted().toArray();
        return values.length == 0 ? OptionalDouble.empty()
                : OptionalDouble.of(medianOfSorted(values));
    }

    private static OptionalDouble ratioMedian(List<SimulationMetrics> runs,
                            Function<SimulationMetrics, OptionalDouble> metric) {
        // Ratios must be calculated per run before aggregation, not from median counts.
        double[] values = runs.stream().map(metric).flatMapToDouble(OptionalDouble::stream)
                .sorted().toArray();
        if (values.length == 0) {
            return OptionalDouble.empty();
        }
        int middle = values.length / 2;
        return OptionalDouble.of(values.length % 2 == 1 ? values[middle]
                : values[middle - 1] / 2.0 + values[middle] / 2.0);
    }

    private static double medianOfSorted(long[] values) {
        int middle = values.length / 2;
        if (values.length % 2 == 1) {
            return values[middle];
        }
        // Divide before adding to avoid overflowing two long counters.
        return values[middle - 1] / 2.0 + values[middle] / 2.0;
    }
}
