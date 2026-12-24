package dev.retrylab;

import java.util.Objects;

public record OutageScenario(ArrivalSchedule schedule, OutageWindow window) {
    public OutageScenario {
        Objects.requireNonNull(schedule);
        Objects.requireNonNull(window);
        if (window.endMillis() > schedule.durationMillis()) {
            throw new IllegalArgumentException("Outage window must lie inside traffic duration");
        }
    }
}
