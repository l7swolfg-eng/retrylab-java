package dev.retrylab.server;

import dev.retrylab.time.FakeTime;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class RequestBucketsTest {
    @Test
    void recordsByArrivalTimeAndReturnsSortedIndependentSnapshots() {
        FakeTime time = new FakeTime();
        RequestBuckets recorder = new RequestBuckets(time);

        recorder.record(false);
        time.advance(99);
        long arrival = time.nanoTime();
        time.advance(1);
        recorder.record(true);
        recorder.recordAt(arrival, true);

        List<RequestBuckets.Bucket> snapshot = recorder.snapshot();
        assertEquals(List.of(new RequestBuckets.Bucket(0, 2, 1),
                new RequestBuckets.Bucket(1, 1, 1)), snapshot);

        time.advance(200);
        recorder.record(false);
        assertEquals(2, snapshot.size());
        assertEquals(new RequestBuckets.Bucket(3, 1, 0), recorder.snapshot().getLast());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
    }

    @Test
    void concurrentRecordingDoesNotLoseArrivalsOrRejections() throws Exception {
        FakeTime time = new FakeTime();
        RequestBuckets recorder = new RequestBuckets(time);
        long bucketOne = TimeUnit.MILLISECONDS.toNanos(100);
        CountDownLatch start = new CountDownLatch(1);

        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int worker = 0; worker < 40; worker++) {
                futures.add(workers.submit(() -> {
                    start.await();
                    for (int i = 0; i < 100; i++) {
                        long arrival = i < 50 ? 0 : bucketOne;
                        recorder.recordAt(arrival, i % 2 == 0);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertEquals(List.of(new RequestBuckets.Bucket(0, 2000, 1000),
                new RequestBuckets.Bucket(1, 2000, 1000)), recorder.snapshot());
    }
}
