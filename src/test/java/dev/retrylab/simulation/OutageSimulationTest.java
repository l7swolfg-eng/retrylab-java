package dev.retrylab.simulation;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.ServerMode;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutageSimulationTest {
    @Test
    void breakerReducesServerReceiptsDuringSustainedOutage() throws Exception {
        // Real local HTTP integration: enough offered arrivals to warm up and observe sustained failure.
        // No simulated processing or retry sleeps, and no assertions on exact response timing.
        OutageScenario outage = new OutageScenario(new ArrivalSchedule(40, 1600),
                new OutageWindow(200, 1200));
        ServerMode.Capacity server = new ServerMode.Capacity(100, 0, null);
        RetryPolicy policy = new RetryPolicy(3, 0);
        int clients = outage.schedule().clientCount();

        LoadSimulation.Config baseline = new LoadSimulation.Config(clients, server, policy,
                0, 42, 1, null, null, outage);
        LoadSimulation.Config protectedConfig = new LoadSimulation.Config(clients, server, policy,
                0, 42, 1, null, new CircuitBreaker.Config(100, 1, 2000), outage);

        SimulationMetrics unprotected = LoadSimulation.runOnce(baseline, LoadSimulation.Strategy.FIXED, 0);
        SimulationMetrics guarded = LoadSimulation.runOnce(protectedConfig, LoadSimulation.Strategy.FIXED, 0);
        OutageMetrics before = unprotected.outage().orElseThrow();
        OutageMetrics after = guarded.outage().orElseThrow();

        assertEquals(40, before.originalArrivalsDuringOutage());
        assertEquals(before.originalArrivalsDuringOutage(), after.originalArrivalsDuringOutage());
        assertEquals(clients, unprotected.successfulClients() + unprotected.clientsGaveUp());
        assertEquals(clients, guarded.successfulClients() + guarded.clientsGaveUp());
        assertTrue(guarded.breakerPrevented() > 0);
        assertTrue(after.requestsReceivedDuringOutage() < before.requestsReceivedDuringOutage(),
                "Breaker should reduce actual traffic during the outage");
        assertTrue(after.retryAmplification().orElseThrow() < before.retryAmplification().orElseThrow());
    }
}
