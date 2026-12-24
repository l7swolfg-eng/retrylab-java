package dev.retrylab;

/** Half-open interval of simulated service failure, relative to the run start. */
public record OutageWindow(long startMillis, long endMillis) {
    public OutageWindow {
        if (startMillis < 0 || endMillis <= startMillis) {
            throw new IllegalArgumentException("Outage requires 0 <= start < end");
        }
    }

    public boolean contains(long elapsedMillis) {
        return elapsedMillis >= startMillis && elapsedMillis < endMillis;
    }
}
