package dev.retrylab.simulation;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.retry.RetryStrategy;
import dev.retrylab.server.RequestBuckets;
import dev.retrylab.server.ServerMode;

import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class LoadSimulationTest {
    @Test
    void summaryFreezesBothRunOrderAndEachRunsBuckets() {
        var bucket = new RequestBuckets.Bucket(0, 1, 0);
        var buckets = new ArrayList<>(List.of(bucket));
        var metrics = SimulationMetrics.from(List.of(), buckets);
        var runs = new ArrayList<>(List.of(metrics));
        var summary = new LoadSimulation.StrategySummary(
                LoadSimulation.Strategy.FIXED, runs, SimulationSummary.median(runs));
        buckets.clear();
        runs.clear();

        assertEquals(List.of(metrics), summary.runs());
        assertEquals(List.of(bucket), summary.runs().getFirst().buckets());
        assertThrows(UnsupportedOperationException.class, summary.runs()::clear);
        assertThrows(UnsupportedOperationException.class, metrics.buckets()::clear);
    }

    @Test
    void repeatedLocalSimulationsAccountForEveryClient() throws Exception {
        // Zero simulated delays: exercise real HTTP concurrency without real retry sleeps.
        LoadSimulation.Config config = new LoadSimulation.Config(20,
                new ServerMode.Capacity(5, 0, null), new RetryPolicy(3, 0), 0, 42, 2);
        List<LoadSimulation.Strategy> strategies = List.of(LoadSimulation.Strategy.FIXED,
                LoadSimulation.Strategy.EXPONENTIAL, LoadSimulation.Strategy.JITTER);
        List<LoadSimulation.StrategySummary> summaries = LoadSimulation.compare(config, strategies);

        assertEquals(strategies, summaries.stream().map(LoadSimulation.StrategySummary::strategy).toList());
        for (LoadSimulation.StrategySummary summary : summaries) {
            assertEquals(2, summary.runs().size());
            assertEquals(SimulationSummary.median(summary.runs()), summary.median());

            for (SimulationMetrics metrics : summary.runs()) {
                assertEquals(20, metrics.successfulClients() + metrics.clientsGaveUp());
                assertEquals(0, metrics.budgetPrevented());
                assertEquals(0, metrics.breakerPrevented());
                assertTrue(metrics.totalRequestsSent() >= 20);
                assertTrue(metrics.totalRequestsSent() <= 60);
                assertTrue(metrics.requestsReceived() >= metrics.successfulClients());
                assertTrue(metrics.requestsRejected() <= metrics.requestsReceived());
                assertTrue(metrics.peakRequestsAfterBucketZero() <= metrics.requestsReceived());
                assertEquals(metrics.requestsReceived() == 0 ? OptionalDouble.empty()
                        : OptionalDouble.of((double) metrics.requestsRejected()
                                / metrics.requestsReceived()), metrics.rejectionRate());
                assertEquals(metrics.successfulClients() == 0 ? OptionalDouble.empty()
                        : OptionalDouble.of((double) metrics.totalRequestsSent()
                                / metrics.successfulClients()), metrics.requestsPerSuccessfulClient());
                assertEquals(metrics.successfulClients() > 0, metrics.successP50Millis().isPresent());
                assertEquals(metrics.successfulClients() > 0, metrics.successP95Millis().isPresent());
                assertEquals(metrics.clientsGaveUp() > 0, metrics.giveUpP50Millis().isPresent());
                if (metrics.successP95Millis().isPresent()) {
                    assertTrue(metrics.successP50Millis().getAsLong()
                            <= metrics.successP95Millis().getAsLong());
                    assertTrue(metrics.successP95Millis().getAsLong()
                            <= metrics.allClientsFinishedMillis());
                }
            }
        }
    }

    @Test
    void guardedRunsAccountForBlockedRequestsWithoutCountingThemAsSends() throws Exception {
        LoadSimulation.Config config = new LoadSimulation.Config(20, new ServerMode.Capacity(5, 0, null),
                new RetryPolicy(4, 0), 0, 42, 2,
                new RetryBudget.Config(0.2, 1), new CircuitBreaker.Config(50, 2, 1000));
        var summaries = LoadSimulation.compare(config, List.of(LoadSimulation.Strategy.FIXED,
                LoadSimulation.Strategy.JITTER));

        for (var summary : summaries) {
            assertEquals(2, summary.runs().size());
            assertEquals(SimulationSummary.median(summary.runs()), summary.median());
            for (SimulationMetrics metrics : summary.runs()) {
                assertEquals(20, metrics.successfulClients() + metrics.clientsGaveUp());
                assertTrue(metrics.budgetPrevented() + metrics.breakerPrevented() <= metrics.clientsGaveUp());
                assertTrue(metrics.totalRequestsSent() >= 20 - metrics.breakerPrevented());
                assertTrue(metrics.totalRequestsSent() <= 80);
                assertTrue(metrics.requestsRejected() <= metrics.requestsReceived());
            }
        }
    }

    @Test
    void simulationClientUsesHttp11() {
        try (var network = Executors.newVirtualThreadPerTaskExecutor();
             HttpClient client = LoadSimulation.createHttpClient(network)) {
            assertEquals(HttpClient.Version.HTTP_1_1, client.version());
        }
    }

    @Test
    void seedCreatesIndependentReproducibleJitterStrategies() {
        RetryStrategy first = LoadSimulation.Strategy.JITTER.create(100, 42);
        RetryStrategy second = LoadSimulation.Strategy.JITTER.create(100, 42);
        for (int i = 1; i <= 10; i++) {
            assertEquals(first.delayMillis(i), second.delayMillis(i));
        }
    }

    @Test
    void validatesSimulationConfigAndRunIndex() {
        ServerMode.Capacity mode = new ServerMode.Capacity(5, 0, null);
        RetryPolicy policy = new RetryPolicy(3, 0);
        assertThrows(IllegalArgumentException.class,
                () -> new LoadSimulation.Config(0, mode, policy, 0, 42, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new LoadSimulation.Config(1, mode, policy, -1, 42, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new LoadSimulation.Config(1, mode, policy, 0, 42, 0));
        LoadSimulation.Config config = new LoadSimulation.Config(1, mode, policy, 0, 42, 1);
        assertThrows(IllegalArgumentException.class,
                () -> LoadSimulation.runOnce(config, LoadSimulation.Strategy.FIXED, 1));
    }
}
