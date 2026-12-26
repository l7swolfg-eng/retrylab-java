package dev.retrylab.server;

import java.util.SplittableRandom;
import java.util.concurrent.Semaphore;

final class RequestAdmission {
    private final ServerMode mode;
    private final Semaphore permits;
    private final SplittableRandom random;

    RequestAdmission(ServerMode mode) {
        this.mode = mode;
        ServerMode.Capacity capacity = mode.capacitySettings();
        this.permits = capacity == null ? null : new Semaphore(capacity.maxInFlight());
        this.random = mode instanceof ServerMode.RandomFailures failures
                ? new SplittableRandom(failures.seed()) : null;
    }

    boolean tryAcquire(long requestNumber) {
        return switch (mode) {
            case ServerMode.FirstRequests first -> requestNumber > first.failures();
            case ServerMode.RandomFailures failures -> nextSample() >= failures.failureRate();
            // Never queue overloaded requests behind accepted requests.
            case ServerMode.Capacity ignored -> permits.tryAcquire();
            case ServerMode.Outage ignored -> permits.tryAcquire();
        };
    }

    private synchronized double nextSample() {
        // A seeded generator has mutable state and must not be advanced concurrently.
        return random.nextDouble();
    }

    void release() {
        if (permits != null) {
            permits.release();
        }
    }
}
