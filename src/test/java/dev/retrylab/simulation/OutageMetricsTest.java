package dev.retrylab.simulation;

import dev.retrylab.server.OutageWindow;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

import static dev.retrylab.retry.RetryExecutor.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class OutageMetricsTest {
    @Test
    void amplificationAndCohortsUseScheduledArrivalsIncludingBlockedOriginals() {
        OutageScenario scenario = scenario(100, 1000, 100, 350);
        List<SimulationMetrics.ClientCompletion> clients = new ArrayList<>(List.of(
                client(0, true), client(90, false),
                client(100, false), client(200, false), client(349, true),
                client(350, false)));
        // One failure in the first full bucket still yields 29/30 across the window.
        for (int bucket = 4; bucket <= 6; bucket++) {
            for (int i = 0; i < 10; i++) {
                clients.add(client(bucket * 100L + i * 10, bucket != 4 || i != 0));
            }
        }

        OutageMetrics metrics = OutageMetrics.from(clients, scenario, 6);
        assertEquals(6, metrics.requestsReceivedDuringOutage());
        assertEquals(3, metrics.originalArrivalsDuringOutage());
        assertEquals(OptionalDouble.of(2), metrics.retryAmplification());
        assertEquals(OptionalDouble.of(0.5), metrics.beforeSuccessRate());
        assertEquals(OptionalDouble.of(1.0 / 3), metrics.duringSuccessRate());
        assertEquals(OptionalDouble.of(29.0 / 31), metrics.afterSuccessRate());
        assertEquals(OptionalLong.of(350), metrics.recoveryMillis());
    }

    @Test
    void recoveryUsesFirstQualifyingRollingWindow() {
        OutageScenario scenario = scenario(100, 1000, 100, 300);
        List<SimulationMetrics.ClientCompletion> clients = new ArrayList<>();
        for (int bucket = 3; bucket <= 6; bucket++) {
            for (int i = 0; i < 10; i++) {
                clients.add(client(bucket * 100L + i * 10, bucket != 3));
            }
        }

        assertEquals(OptionalLong.of(400), OutageMetrics.from(clients, scenario, 0).recoveryMillis());
    }

    @Test
    void recoveryIsUndefinedForGapsPartialBucketsAndLowSuccess() {
        OutageScenario scenario = scenario(100, 650, 100, 300);
        assertEquals(OptionalLong.empty(), OutageMetrics.from(List.of(
                client(300, true), client(500, true), client(600, true)), scenario, 0)
                .recoveryMillis());

        List<SimulationMetrics.ClientCompletion> clients = new ArrayList<>();
        for (int bucket = 3; bucket <= 5; bucket++) {
            for (int i = 0; i < 10; i++) {
                clients.add(client(bucket * 100L + i * 10, bucket != 3 || i >= 2));
            }
        }
        // 28/30 is below 95%; the next (partial) bucket cannot qualify.
        clients.add(client(600, true));
        assertEquals(OptionalLong.empty(), OutageMetrics.from(clients, scenario, 0).recoveryMillis());
    }

    @Test
    void undefinedCohortsHaveNoRatioAndLatenciesAreRelativeToEachArrival() {
        OutageScenario scenario = scenario(10, 1000, 100, 300);
        SimulationMetrics metrics = SimulationMetrics.from(List.of(
                new SimulationMetrics.ClientCompletion(1, SUCCESS, 400, 450),
                new SimulationMetrics.ClientCompletion(0, CIRCUIT_OPEN, 600, 601)),
                List.of(), scenario, 0);

        OutageMetrics outage = metrics.outage().orElseThrow();
        assertEquals(OptionalDouble.empty(), outage.retryAmplification());
        assertEquals(OptionalDouble.empty(), outage.beforeSuccessRate());
        assertEquals(OptionalDouble.empty(), outage.duringSuccessRate());
        assertEquals(OptionalDouble.of(0.5), outage.afterSuccessRate());
        assertEquals(OptionalLong.of(50), metrics.successP50Millis());
        assertEquals(OptionalLong.of(1), metrics.giveUpP50Millis());
        assertEquals(601, metrics.allClientsFinishedMillis());
    }

    @Test
    void summaryAggregatesPerRunRatesAndReportsNumberOfRecoveredRuns() {
        OutageScenario scenario = scenario(10, 1000, 100, 300);
        SimulationMetrics first = SimulationMetrics.from(List.of(
                client(100, false), client(200, true),
                client(300, true), client(400, true), client(500, true)),
                List.of(), scenario, 6);
        SimulationMetrics second = SimulationMetrics.from(List.of(
                client(100, false), client(200, false), client(300, false)),
                List.of(), scenario, 2);

        SimulationSummary.OutageSummary summary = SimulationSummary.median(List.of(first, second))
                .outage().orElseThrow();
        assertEquals(4.0, summary.requestsReceivedDuringOutage());
        assertEquals(2.0, summary.originalArrivalsDuringOutage());
        assertEquals(OptionalDouble.of(2), summary.retryAmplification());
        assertEquals(OptionalDouble.of(0.25), summary.duringSuccessRate());
        assertEquals(OptionalDouble.of(0.5), summary.afterSuccessRate());
        assertEquals(OptionalDouble.of(300), summary.recoveryMillis());
        assertEquals(1, summary.recoveredRuns());
        assertEquals(2, summary.totalRuns());
        assertEquals(OptionalDouble.empty(), SimulationSummary.median(List.of(second))
                .outage().orElseThrow().recoveryMillis());
    }

    private static OutageScenario scenario(int rate, long duration, long start, long end) {
        return new OutageScenario(new ArrivalSchedule(rate, duration), new OutageWindow(start, end));
    }

    private static SimulationMetrics.ClientCompletion client(long arrival, boolean success) {
        return new SimulationMetrics.ClientCompletion(success ? 1 : 0,
                success ? SUCCESS : CIRCUIT_OPEN, arrival, arrival + 2);
    }
}
