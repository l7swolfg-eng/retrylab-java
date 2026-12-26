package dev.retrylab.simulation;

import dev.retrylab.server.OutageWindow;

import java.util.Objects;

/**
 * Places an outage window inside an open-loop arrival schedule.
 * @param schedule offered arrivals
 * @param window half-open failure interval
 */
public record OutageScenario(ArrivalSchedule schedule, OutageWindow window) {
    /**
     * Checks that all outage time falls inside the original traffic interval.
     * @param schedule fixed-rate original arrivals
     * @param window half-open outage interval
     * @throws IllegalArgumentException if the window extends past the traffic interval
     */
    public OutageScenario {
        Objects.requireNonNull(schedule);
        Objects.requireNonNull(window);
        if (window.endMillis() > schedule.durationMillis()) {
            throw new IllegalArgumentException("Outage window must lie inside traffic duration");
        }
    }
}
