package dev.retrylab;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.server.OutageWindow;
import dev.retrylab.server.ServerMode;
import dev.retrylab.simulation.ArrivalSchedule;
import dev.retrylab.simulation.LoadSimulation;
import dev.retrylab.simulation.OutageScenario;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SimulationOptionsTest {
    @Test
    void optionsSnapshotTheSelectedStrategies() {
        var defaults = RetryComparison.parseSimulation(new String[0]);
        var choices = new ArrayList<>(defaults.strategies());
        var options = new RetryComparison.Options(defaults.config(), choices, null);
        choices.clear();

        assertEquals(defaults.strategies(), options.strategies());
        assertThrows(UnsupportedOperationException.class, options.strategies()::clear);
    }

    @Test
    void defaultsAndAllFlagsAreParsed() {
        RetryComparison.Options defaults = RetryComparison.parseSimulation(new String[]{});
        assertEquals(200, defaults.config().clients());
        assertEquals(new ServerMode.Capacity(20, 100, null), defaults.config().serverMode());
        assertEquals(new RetryPolicy(5, 30_000), defaults.config().policy());
        assertEquals(100, defaults.config().initialDelayMillis());
        assertEquals(42, defaults.config().seed());
        assertEquals(1, defaults.config().runs());
        assertEquals(3, defaults.strategies().size());
        assertNull(defaults.config().budget());
        assertNull(defaults.config().breaker());
        assertNull(defaults.config().outage());
        assertNull(defaults.outputDirectory());

        RetryComparison.Options options = RetryComparison.parseSimulation(new String[]{
                "--clients", "20", "--capacity", "5", "--strategies", "jitter,fixed",
                "--seed", "7", "--runs", "3", "--max-attempts", "4",
                "--initial-delay-ms", "25", "--max-delay-ms", "200",
                "--processing-ms", "75", "--retry-after-seconds", "2",
                "--budget", "0.2", "--budget-capacity", "8", "--breaker", "50,20,2000"
        });
        assertEquals(20, options.config().clients());
        assertEquals(new ServerMode.Capacity(5, 75, 2L), options.config().serverMode());
        assertEquals(new RetryPolicy(4, 200), options.config().policy());
        assertEquals(25, options.config().initialDelayMillis());
        assertEquals(7, options.config().seed());
        assertEquals(3, options.config().runs());
        assertEquals(new RetryBudget.Config(0.2, 8), options.config().budget());
        assertEquals(new CircuitBreaker.Config(50, 20, 2000), options.config().breaker());
        assertEquals(new RetryBudget.Config(0.2, 10),
                RetryComparison.parseSimulation(new String[]{"--budget", "0.2"}).config().budget());
        assertEquals(List.of(LoadSimulation.Strategy.JITTER, LoadSimulation.Strategy.FIXED),
                options.strategies());
    }

    @Test
    void parsesOutageDefaultsAndExplicitTimingFlags() {
        var defaults = RetryComparison.parseSimulation(new String[]{"--scenario", "outage"}).config();
        assertEquals(1000, defaults.clients());
        assertEquals(new OutageScenario(new ArrivalSchedule(100, 10_000),
                new OutageWindow(3000, 6000)), defaults.outage());
        assertNull(RetryComparison.parseSimulation(new String[]{"--scenario", "burst", "--clients", "20"})
                .config().outage());

        var configured = RetryComparison.parseSimulation(new String[]{"--scenario", "outage", "--rate", "40",
                "--duration-ms", "1500", "--outage-start-ms", "150", "--outage-end-ms", "800"})
                .config();
        assertEquals(60, configured.clients());
        assertEquals(new OutageScenario(new ArrivalSchedule(40, 1500),
                new OutageWindow(150, 800)), configured.outage());
    }
}
