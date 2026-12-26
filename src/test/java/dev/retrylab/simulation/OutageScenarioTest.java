package dev.retrylab.simulation;

import dev.retrylab.server.OutageWindow;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutageScenarioTest {
    @Test
    void outageMayEndAtButNotAfterTheEndOfTraffic() {
        OutageWindow window = new OutageWindow(125, 275);
        assertThrows(IllegalArgumentException.class, () ->
                new OutageScenario(new ArrivalSchedule(10, 200), window));
        assertEquals(window, new OutageScenario(new ArrivalSchedule(10, 275), window).window());
    }
}
