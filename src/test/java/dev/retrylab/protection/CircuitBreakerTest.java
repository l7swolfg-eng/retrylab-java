package dev.retrylab.protection;

import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static dev.retrylab.protection.CircuitBreaker.Signal.*;
import static dev.retrylab.protection.CircuitBreaker.State.*;
import static org.junit.jupiter.api.Assertions.*;

class CircuitBreakerTest {
    @Test
    void defaultsWaitForEntireWindowAndCountInterleavedFailures() {
        CircuitBreaker breaker = new CircuitBreaker(new FakeTime());
        assertEquals(CLOSED, breaker.state());
        for (int i = 0; i < 19; i++) {
            complete(breaker, i % 2 == 0 ? SUCCESS : RETRYABLE_FAILURE);
            assertEquals(CLOSED, breaker.state());
        }

        // Exactly 10 of 20 relevant completed requests failed.
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
    }

    @Test
    void slidingWindowEvictsOldSamples() {
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(75, 4, 100),
                new FakeTime());
        for (var signal : List.of(RETRYABLE_FAILURE, RETRYABLE_FAILURE, SUCCESS, SUCCESS,
                RETRYABLE_FAILURE, RETRYABLE_FAILURE)) {
            complete(breaker, signal);
            assertEquals(CLOSED, breaker.state());
        }
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void nonRetryableFailuresAndCancelledCallsDoNotEnterClosedWindow() {
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(50, 4, 100),
                new FakeTime());
        complete(breaker, RETRYABLE_FAILURE);
        for (int i = 0; i < 10; i++) {
            complete(breaker, NON_RETRYABLE_FAILURE);
            breaker.tryAcquire().orElseThrow().close();
        }
        complete(breaker, SUCCESS);
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void successfulHalfOpenTrialClosesAndClearsWindowAtExactCooldown() {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = openBreaker(time);
        time.advance(99);
        assertEquals(OPEN, breaker.state());
        assertTrue(breaker.tryAcquire().isEmpty());
        time.advance(1);
        assertEquals(HALF_OPEN, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(CLOSED, breaker.state());

        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void failedHalfOpenTrialRestartsCooldown() {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = openBreaker(time);
        time.advance(100);
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(OPEN, breaker.state());
        time.advance(99);
        assertTrue(breaker.tryAcquire().isEmpty());
        time.advance(1);
        assertEquals(HALF_OPEN, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(CLOSED, breaker.state());
    }

    @Test
    void nonRetryableHalfOpenResponseClosesAndClearsWindow() {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = openBreaker(time);
        time.advance(100);
        complete(breaker, NON_RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(OPEN, breaker.state());
    }

    @Test
    void onlyOneTrialCanBeReservedConcurrentlyAndCancellationReleasesIt() throws Exception {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = openBreaker(time);
        time.advance(100);
        CountDownLatch start = new CountDownLatch(1);
        List<CircuitBreaker.Permit> admitted = new ArrayList<>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Optional<CircuitBreaker.Permit>>> calls = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                calls.add(workers.submit(() -> {
                    start.await();
                    return breaker.tryAcquire();
                }));
            }
            start.countDown();
            for (var call : calls) {
                call.get().ifPresent(admitted::add);
            }
            assertEquals(1, admitted.size());
            assertTrue(breaker.tryAcquire().isEmpty());
        }
        admitted.getFirst().close();
        assertEquals(HALF_OPEN, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(CLOSED, breaker.state());
    }

    @Test
    void lateAndDuplicateCompletionsCannotChangeNewEpoch() {
        FakeTime time = new FakeTime();
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(50, 2, 100), time);
        CircuitBreaker.Permit lateSuccess = breaker.tryAcquire().orElseThrow();
        CircuitBreaker.Permit lateFailure = breaker.tryAcquire().orElseThrow();
        CircuitBreaker.Permit first = breaker.tryAcquire().orElseThrow();
        first.complete(RETRYABLE_FAILURE);
        first.complete(RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());

        complete(breaker, SUCCESS);
        assertEquals(OPEN, breaker.state());
        lateSuccess.complete(SUCCESS);
        assertEquals(OPEN, breaker.state());
        time.advance(100);
        complete(breaker, SUCCESS);
        lateFailure.complete(RETRYABLE_FAILURE);
        assertEquals(CLOSED, breaker.state());
        complete(breaker, SUCCESS);
        assertEquals(CLOSED, breaker.state());
    }

    @Test
    void validatesBreakerConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker.Config(0, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker.Config(101, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker.Config(Double.NaN, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker.Config(50, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker.Config(50, 20, -1));
        assertEquals(new CircuitBreaker.Config(50, 20, 2000),
                new CircuitBreaker.Config(2000));
    }

    private static CircuitBreaker openBreaker(FakeTime time) {
        CircuitBreaker breaker = new CircuitBreaker(new CircuitBreaker.Config(50, 2, 100), time);
        complete(breaker, SUCCESS);
        complete(breaker, RETRYABLE_FAILURE);
        assertEquals(OPEN, breaker.state());
        return breaker;
    }

    private static void complete(CircuitBreaker breaker, CircuitBreaker.Signal signal) {
        try (var permit = breaker.tryAcquire().orElseThrow()) {
            permit.complete(signal);
        }
    }
}
