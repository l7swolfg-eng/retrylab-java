package dev.retrylab.protection;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class RetryBudgetTest {
    @Test
    void fullInitialReserveAndFractionalRefillAreExact() {
        RetryBudget budget = new RetryBudget(0.2);
        assertEquals(10.0, budget.availableTokens());
        for (int i = 0; i < 10; i++) {
            assertTrue(budget.trySpendRetry());
        }
        assertTrue(!budget.trySpendRetry());
        for (int i = 0; i < 4; i++) {
            budget.onOriginalRequest();
            assertTrue(!budget.trySpendRetry());
        }
        assertEquals(0.8, budget.availableTokens());
        budget.onOriginalRequest();
        assertTrue(budget.trySpendRetry());
        assertEquals(0.0, budget.availableTokens());
    }

    @Test
    void depositsAreCappedAndZeroRatioNeverRefills() {
        RetryBudget budget = new RetryBudget(0.5, 2);
        assertTrue(budget.trySpendRetry());
        for (int i = 0; i < 20; i++) {
            budget.onOriginalRequest();
        }
        assertEquals(2.0, budget.availableTokens());
        assertTrue(budget.trySpendRetry());
        assertTrue(budget.trySpendRetry());
        assertTrue(!budget.trySpendRetry());

        RetryBudget zero = new RetryBudget(0, 1);
        assertTrue(zero.trySpendRetry());
        zero.onOriginalRequest();
        assertTrue(!zero.trySpendRetry());
    }

    @Test
    void concurrentSpendingCannotOverdrawReserve() throws Exception {
        RetryBudget budget = new RetryBudget(0.2, 10);
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                calls.add(workers.submit(() -> {
                    start.await();
                    return budget.trySpendRetry();
                }));
            }
            start.countDown();
            int granted = 0;
            for (Future<Boolean> call : calls) {
                if (call.get()) {
                    granted++;
                }
            }
            assertEquals(10, granted);
            assertEquals(0.0, budget.availableTokens());

            List<Future<?>> deposits = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                deposits.add(workers.submit(budget::onOriginalRequest));
            }
            for (Future<?> deposit : deposits) {
                deposit.get();
            }
            assertEquals(5.0, budget.availableTokens());
        }
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new RetryBudget(-0.1));
        assertThrows(IllegalArgumentException.class, () -> new RetryBudget(1.1));
        assertThrows(IllegalArgumentException.class, () -> new RetryBudget(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new RetryBudget(0.2, 0));
    }
}
