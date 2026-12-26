package dev.retrylab.simulation;

import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.server.RequestBuckets;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class SimulationMetricsTest {
    @Test
    void calculatesMetricsWithoutMixingFailedClientsIntoSuccessPercentiles() {
        List<SimulationMetrics.ClientCompletion> clients = List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 40),
                new SimulationMetrics.ClientCompletion(3, RetryExecutor.Outcome.SUCCESS, 20),
                new SimulationMetrics.ClientCompletion(2, RetryExecutor.Outcome.SUCCESS, 30),
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 10),
                new SimulationMetrics.ClientCompletion(3, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 100),
                new SimulationMetrics.ClientCompletion(3, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 1));
        List<RequestBuckets.Bucket> buckets = List.of(
                new RequestBuckets.Bucket(0, 8, 4),
                new RequestBuckets.Bucket(1, 5, 5));

        SimulationMetrics metrics = SimulationMetrics.from(clients, buckets);
        assertEquals(13, metrics.totalRequestsSent());
        assertEquals(13, metrics.requestsReceived());
        assertEquals(9, metrics.requestsRejected());
        assertEquals(5, metrics.peakRequestsAfterBucketZero());
        assertEquals(OptionalDouble.of(9.0 / 13), metrics.rejectionRate());
        assertEquals(OptionalDouble.of(13.0 / 4), metrics.requestsPerSuccessfulClient());
        assertEquals(100, metrics.allClientsFinishedMillis());
        assertEquals(4, metrics.successfulClients());
        assertEquals(2, metrics.clientsGaveUp());
        assertEquals(OptionalLong.of(20), metrics.successP50Millis());
        assertEquals(OptionalLong.of(40), metrics.successP95Millis());
        assertEquals(OptionalLong.of(1), metrics.giveUpP50Millis());
    }

    @Test
    void countsBlockedSendsSeparatelyAndAllowsZeroAttemptClients() {
        SimulationMetrics metrics = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(0, RetryExecutor.Outcome.CIRCUIT_OPEN, 1),
                new SimulationMetrics.ClientCompletion(2, RetryExecutor.Outcome.CIRCUIT_OPEN, 20),
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.RETRY_BUDGET_EXHAUSTED, 15),
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 10)),
                List.of(new RequestBuckets.Bucket(0, 4, 3)));

        assertEquals(4, metrics.totalRequestsSent());
        assertEquals(1, metrics.successfulClients());
        assertEquals(3, metrics.clientsGaveUp());
        assertEquals(1, metrics.budgetPrevented());
        assertEquals(2, metrics.breakerPrevented());
        assertEquals(OptionalDouble.of(4), metrics.requestsPerSuccessfulClient());

        SimulationMetrics second = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(0, RetryExecutor.Outcome.CIRCUIT_OPEN, 0)),
                List.of());
        SimulationSummary median = SimulationSummary.median(List.of(metrics, second));
        assertEquals(0.5, median.budgetPrevented());
        assertEquals(1.5, median.breakerPrevented());
        assertThrows(IllegalArgumentException.class, () ->
                new SimulationMetrics.ClientCompletion(0, RetryExecutor.Outcome.SUCCESS, 0));
    }

    @Test
    void emptyGroupsHaveUndefinedPercentiles() {
        SimulationMetrics failuresOnly = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(2, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 10)), List.of());
        assertEquals(OptionalLong.empty(), failuresOnly.successP50Millis());
        assertEquals(OptionalLong.empty(), failuresOnly.successP95Millis());
        assertEquals(OptionalLong.of(10), failuresOnly.giveUpP50Millis());

        SimulationMetrics successOnly = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 25)), List.of());
        assertEquals(OptionalLong.of(25), successOnly.successP50Millis());
        assertEquals(OptionalLong.of(25), successOnly.successP95Millis());
        assertEquals(OptionalLong.empty(), successOnly.giveUpP50Millis());

        SimulationMetrics empty = SimulationMetrics.from(List.of(), List.of());
        assertEquals(0, empty.peakRequestsAfterBucketZero());
        assertEquals(OptionalDouble.empty(), empty.rejectionRate());
        assertEquals(OptionalDouble.empty(), empty.requestsPerSuccessfulClient());
        assertEquals(0, empty.allClientsFinishedMillis());
    }

    @Test
    void bucketZeroIsExcludedFromPeakButNotTotalsOrRejectionRate() {
        List<RequestBuckets.Bucket> buckets = List.of(
                new RequestBuckets.Bucket(0, 200, 180),
                new RequestBuckets.Bucket(1, 12, 4),
                new RequestBuckets.Bucket(3, 20, 1));
        List<SimulationMetrics.ClientCompletion> completions = List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 100));

        SimulationMetrics metrics = SimulationMetrics.from(completions, buckets);
        assertEquals(20, metrics.peakRequestsAfterBucketZero());
        assertEquals(232, metrics.requestsReceived());
        assertEquals(185, metrics.requestsRejected());
        assertEquals(OptionalDouble.of(185.0 / 232), metrics.rejectionRate());
        assertEquals(3, buckets.size());
        assertEquals(new RequestBuckets.Bucket(0, 200, 180), buckets.getFirst());
    }

    @Test
    void peakIsZeroWhenThereAreNoLaterBuckets() {
        SimulationMetrics metrics = SimulationMetrics.from(List.of(), List.of(
                new RequestBuckets.Bucket(0, 200, 100)));
        assertEquals(0, metrics.peakRequestsAfterBucketZero());
        assertEquals(OptionalDouble.of(0.5), metrics.rejectionRate());
    }

    @Test
    void ratiosAreUndefinedOnlyWhenDenominatorIsZero() {
        SimulationMetrics metrics = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(3, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 5)), List.of(
                new RequestBuckets.Bucket(0, 3, 3)));
        assertEquals(OptionalDouble.of(1), metrics.rejectionRate());
        assertEquals(OptionalDouble.empty(), metrics.requestsPerSuccessfulClient());

        SimulationMetrics noRejections = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 5)), List.of(
                new RequestBuckets.Bucket(0, 1, 0)));
        assertEquals(OptionalDouble.of(0), noRejections.rejectionRate());
        assertEquals(OptionalDouble.of(1), noRejections.requestsPerSuccessfulClient());

        SimulationMetrics transportFailure = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 5)), List.of());
        assertEquals(OptionalDouble.empty(), transportFailure.rejectionRate());
        assertEquals(OptionalDouble.empty(), transportFailure.requestsPerSuccessfulClient());
    }

    @Test
    void medianUsesPerRunRatiosRatherThanRatiosOfMedianCounts() {
        SimulationMetrics first = new SimulationMetrics(10, 10, 9, 3, 100, 1, 9, 0, 0,
                OptionalLong.of(100), OptionalLong.of(100), OptionalLong.of(50));
        SimulationMetrics second = new SimulationMetrics(100, 100, 10, 30, 100, 10, 0, 0, 0,
                OptionalLong.of(100), OptionalLong.of(100), OptionalLong.empty());
        SimulationMetrics third = new SimulationMetrics(20, 20, 1, 5, 100, 1, 9, 0, 0,
                OptionalLong.of(100), OptionalLong.of(100), OptionalLong.of(50));

        SimulationSummary median = SimulationSummary.median(List.of(first, second, third));
        assertEquals(OptionalDouble.of(0.1), median.rejectionRate());
        assertEquals(0.45, median.requestsRejected() / median.requestsReceived());
        assertEquals(OptionalDouble.of(10.0), median.requestsPerSuccessfulClient());
        assertEquals(5.0, median.peakRequestsAfterBucketZero());
        // The median of sent/success is 10; dividing median counts would give 20.
        assertEquals(20.0, median.totalRequestsSent() / median.successfulClients());
    }

    @Test
    void ratioMediansOmitUndefinedRunsButPreserveTrueZeros() {
        SimulationMetrics undefined = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 5)), List.of());
        SimulationMetrics zero = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, 5)), List.of(
                new RequestBuckets.Bucket(0, 1, 0)));
        SimulationMetrics rejected = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(3, RetryExecutor.Outcome.RETRIES_EXHAUSTED, 5)), List.of(
                new RequestBuckets.Bucket(0, 3, 3)));

        SimulationSummary mixed = SimulationSummary.median(List.of(undefined, zero, rejected));
        assertEquals(OptionalDouble.of(0.5), mixed.rejectionRate());
        assertEquals(OptionalDouble.of(1.0), mixed.requestsPerSuccessfulClient());
        SimulationSummary empty = SimulationSummary.median(List.of(undefined));
        assertEquals(OptionalDouble.empty(), empty.rejectionRate());
        assertEquals(OptionalDouble.empty(), empty.requestsPerSuccessfulClient());
    }

    @Test
    void nearestRankP95DoesNotAlwaysSelectTheMaximum() {
        var clients = java.util.stream.IntStream.rangeClosed(1, 20)
                .mapToObj(i -> new SimulationMetrics.ClientCompletion(1, RetryExecutor.Outcome.SUCCESS, i)).toList();
        SimulationMetrics metrics = SimulationMetrics.from(clients, List.of());
        assertEquals(OptionalLong.of(10), metrics.successP50Millis());
        assertEquals(OptionalLong.of(19), metrics.successP95Millis());
    }

    @Test
    void aggregatesPerMetricMediansAndIgnoresUndefinedGroupLatencies() {
        SimulationMetrics a = new SimulationMetrics(10, 9, 3, 6, 110, 3, 1, 0, 0,
                OptionalLong.of(20), OptionalLong.of(100), OptionalLong.of(110));
        SimulationMetrics b = new SimulationMetrics(15, 15, 9, 8, 200, 4, 0, 0, 0,
                OptionalLong.of(40), OptionalLong.of(200), OptionalLong.empty());

        SimulationSummary median = SimulationSummary.median(List.of(a, b));
        assertEquals(12.5, median.totalRequestsSent());
        assertEquals(12.0, median.requestsReceived());
        assertEquals(6.0, median.requestsRejected());
        assertEquals(7.0, median.peakRequestsAfterBucketZero());
        assertEquals(OptionalDouble.of((3.0 / 9 + 9.0 / 15) / 2), median.rejectionRate());
        assertEquals(OptionalDouble.of((10.0 / 3 + 15.0 / 4) / 2),
                median.requestsPerSuccessfulClient());
        assertEquals(155.0, median.allClientsFinishedMillis());
        assertEquals(3.5, median.successfulClients());
        assertEquals(.5, median.clientsGaveUp());
        assertEquals(OptionalDouble.of(30), median.successP50Millis());
        assertEquals(OptionalDouble.of(150), median.successP95Millis());
        assertEquals(OptionalDouble.of(110), median.giveUpP50Millis());

        SimulationMetrics c = new SimulationMetrics(20, 18, 18, 10, 50, 0, 4, 0, 0,
                OptionalLong.empty(), OptionalLong.empty(), OptionalLong.of(40));
        SimulationSummary odd = SimulationSummary.median(List.of(c, a, b));
        assertEquals(15.0, odd.totalRequestsSent());
        assertEquals(110.0, odd.allClientsFinishedMillis());
        assertEquals(OptionalDouble.of(30), odd.successP50Millis());
        assertEquals(OptionalDouble.of(75), odd.giveUpP50Millis());
        assertEquals(OptionalDouble.empty(), SimulationSummary.median(List.of(c)).successP95Millis());
        assertThrows(IllegalArgumentException.class, () -> SimulationSummary.median(List.of()));
    }
}
