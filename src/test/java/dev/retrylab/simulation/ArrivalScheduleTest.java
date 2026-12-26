package dev.retrylab.simulation;

import dev.retrylab.time.FakeTime;
import dev.retrylab.time.RunTimeline;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArrivalScheduleTest {
    @Test
    void schedulesFractionalIntervalsWithoutAccumulatedRoundingDrift() throws Exception {
        ArrivalSchedule schedule = new ArrivalSchedule(3, 1500);
        assertEquals(5, schedule.clientCount());
        FakeTime time = new FakeTime();
        RunTimeline timeline = new RunTimeline(time);
        timeline.start();

        List<Long> scheduled = new ArrayList<>();
        List<Long> actual = new ArrayList<>();
        for (int i = 0; i < schedule.clientCount(); i++) {
            scheduled.add(schedule.offsetMillis(i));
            schedule.awaitArrival(i, timeline, time);
            actual.add(timeline.elapsedMillis());
        }

        assertEquals(List.of(0L, 333L, 666L, 1000L, 1333L), scheduled);
        assertEquals(List.of(0L, 334L, 667L, 1000L, 1334L), actual);
        assertEquals(List.of(334L, 333L, 333L, 334L), time.sleeps());
    }

    @Test
    void lateDispatchCatchesUpWithoutWaitingForPreviousClients() throws Exception {
        ArrivalSchedule schedule = new ArrivalSchedule(10, 1000);
        FakeTime time = new FakeTime();
        RunTimeline timeline = new RunTimeline(time);
        timeline.start();
        schedule.awaitArrival(0, timeline, time);
        time.advance(250);

        schedule.awaitArrival(1, timeline, time);
        schedule.awaitArrival(2, timeline, time);
        assertTrue(time.sleeps().isEmpty());
        schedule.awaitArrival(3, timeline, time);
        assertEquals(List.of(50L), time.sleeps());
        assertEquals(300, timeline.elapsedMillis());
    }

    @Test
    void arrivalsExcludeDurationEndpointAndValidateConfiguration() {
        ArrivalSchedule schedule = new ArrivalSchedule(100, 10_000);
        assertEquals(1000, schedule.clientCount());
        assertEquals(9990, schedule.offsetMillis(999));
        assertThrows(IllegalArgumentException.class, () -> schedule.offsetMillis(1000));
        assertThrows(IllegalArgumentException.class, () -> schedule.offsetMillis(-1));
        assertThrows(IllegalArgumentException.class, () -> new ArrivalSchedule(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> new ArrivalSchedule(100, 0));
        assertThrows(IllegalArgumentException.class, () -> new ArrivalSchedule(Integer.MAX_VALUE, 2000));
        assertThrows(IllegalArgumentException.class, () -> new ArrivalSchedule(1, Long.MAX_VALUE));
    }

    @Test
    void timelineHasOneMonotonicOrigin() {
        FakeTime time = new FakeTime();
        RunTimeline timeline = new RunTimeline(time);
        assertThrows(IllegalStateException.class, timeline::elapsedMillis);
        time.advance(1000);
        timeline.start();
        time.advance(25);
        assertEquals(25, timeline.elapsedMillis());
        assertThrows(IllegalStateException.class, timeline::start);
    }
}
