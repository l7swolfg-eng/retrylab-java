package dev.retrylab.server;

/**
 * Half-open interval of simulated service failure, relative to the run start.
 * @param startMillis first failed arrival time relative to the origin
 * @param endMillis first unaffected time after the outage
 */
public record OutageWindow(long startMillis, long endMillis) {
    /**
     * Validates a nonempty interval that excludes its upper bound.
     * @param startMillis inclusive start relative to the run origin
     * @param endMillis exclusive end relative to the run origin
     * @throws IllegalArgumentException if the interval is empty, reversed or starts before zero
     */
    public OutageWindow {
        if (startMillis < 0 || endMillis <= startMillis) {
            throw new IllegalArgumentException("Outage requires 0 <= start < end");
        }
    }

    /**
     * Tests a timestamp against the outage bounds.
     * @param elapsedMillis request arrival relative to the run origin
     * @return true at or after the start but strictly before the end
     */
    public boolean contains(long elapsedMillis) {
        return elapsedMillis >= startMillis && elapsedMillis < endMillis;
    }
}
