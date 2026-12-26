package dev.retrylab.time;

/** Separates interruptible waits from the choice of real or virtual time. */
@FunctionalInterface
public interface Sleeper {
    /**
     * Waits before the next scheduled operation.
     * @param millis duration in milliseconds
     * @throws InterruptedException if the calling thread is interrupted
     * @throws IllegalArgumentException if the duration is negative
     */
    void sleep(long millis) throws InterruptedException;

    /**
     * Uses the current thread for interruptible delays.
     * @return a sleeper backed by thread sleep
     */
    static Sleeper system() {
        return Thread::sleep;
    }
}
