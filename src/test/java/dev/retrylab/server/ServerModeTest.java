package dev.retrylab.server;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ServerModeTest {
    @Test
    void firstRequestsRejectsExactlyTheConfiguredCount() {
        RequestAdmission admission = new RequestAdmission(new ServerMode.FirstRequests(2));
        assertTrue(!admission.tryAcquire(1));
        assertTrue(!admission.tryAcquire(2));
        assertTrue(admission.tryAcquire(3));
        admission.release();
        assertTrue(admission.tryAcquire(4));
    }

    @Test
    void seededRandomFailuresAreRepeatable() {
        List<Boolean> first = sample(new ServerMode.RandomFailures(0.4, 42));
        assertEquals(first, sample(new ServerMode.RandomFailures(0.4, 42)));
        assertTrue(!first.equals(sample(new ServerMode.RandomFailures(0.4, 43))));
        assertTrue(first.contains(true));
        assertTrue(first.contains(false));
    }

    @Test
    void zeroAndOneRandomFailureRatesAreExact() {
        assertTrue(sample(new ServerMode.RandomFailures(0, 1)).stream().allMatch(b -> b));
        assertTrue(sample(new ServerMode.RandomFailures(1, 1)).stream().noneMatch(b -> b));
    }

    @Test
    void capacityAdmissionDoesNotQueueAndReleasesPermits() {
        RequestAdmission admission = new RequestAdmission(new ServerMode.Capacity(2));
        assertTrue(admission.tryAcquire(1));
        assertTrue(admission.tryAcquire(2));
        assertTrue(!admission.tryAcquire(3));

        admission.release();
        assertTrue(admission.tryAcquire(4));
        assertTrue(!admission.tryAcquire(5));
        admission.release();
        admission.release();

        assertTrue(admission.tryAcquire(6));
        assertTrue(admission.tryAcquire(7));
        assertTrue(!admission.tryAcquire(8));
        admission.release();
        admission.release();
    }

    @Test
    void validatesModesAndParsesServerArguments() {
        assertEquals(new ServerMode.FirstRequests(2), ServerMode.parse(new String[]{}));
        assertEquals(new ServerMode.FirstRequests(4), ServerMode.parse(new String[]{"4"}));
        assertEquals(new ServerMode.RandomFailures(.25, 42),
                ServerMode.parse(new String[]{"random", ".25", "42"}));
        assertEquals(new ServerMode.Capacity(5, 100, null),
                ServerMode.parse(new String[]{"capacity", "5"}));
        assertEquals(new ServerMode.Capacity(5, 200, 3L),
                ServerMode.parse(new String[]{"capacity", "5", "200", "3"}));

        assertThrows(IllegalArgumentException.class, () -> new ServerMode.FirstRequests(-1));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.RandomFailures(-.1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.RandomFailures(1.1, 1));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.RandomFailures(Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.Capacity(0));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.Capacity(1, -1, null));
        assertThrows(IllegalArgumentException.class, () -> new ServerMode.Capacity(1, 1, -1L));
        assertThrows(IllegalArgumentException.class, () -> ServerMode.parse(new String[]{"random", "0.5"}));
        assertThrows(IllegalArgumentException.class, () -> ServerMode.parse(new String[]{"capacity"}));
    }

    private static List<Boolean> sample(ServerMode.RandomFailures mode) {
        RequestAdmission admission = new RequestAdmission(mode);
        List<Boolean> results = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            boolean accepted = admission.tryAcquire(i);
            results.add(accepted);
            if (accepted) {
                admission.release();
            }
        }
        return results;
    }
}
