package dev.retrylab.server;

import dev.retrylab.time.FakeTime;
import dev.retrylab.time.Sleeper;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RetryLabCapacityTest {
    @Test
    void rejectsWhileCapacityIsHeldAndIncludesRetryAfter() throws Exception {
        verifyRejection(3L);
    }

    @Test
    void rejectsWithoutRetryAfterWhenNotConfigured() throws Exception {
        verifyRejection(null);
    }

    @Test
    void randomServerRepeatsSeededSequenceAfterRestart() throws Exception {
        FakeTime time = new FakeTime();
        RetryLabServer server = new RetryLabServer(
                new ServerMode.RandomFailures(.5, 42), 0, time,
                millis -> { throw new AssertionError("Random mode must not sleep"); });

        List<Integer> first = new ArrayList<>();
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (int run = 0; run < 2; run++) {
                server.start();
                try {
                    List<Integer> statuses = new ArrayList<>();
                    HttpRequest request = request(server);
                    for (int i = 0; i < 12; i++) {
                        statuses.add(client.send(request, HttpResponse.BodyHandlers.ofString())
                                .statusCode());
                    }
                    long rejected = statuses.stream().filter(status -> status == 503).count();
                    assertEquals(List.of(new RequestBuckets.Bucket(0, 12, rejected)),
                            server.requestBuckets());
                    if (run == 0) {
                        first.addAll(statuses);
                    } else {
                        assertEquals(first, statuses);
                    }
                } finally {
                    server.stop();
                }
            }
        }
    }

    private static void verifyRejection(Long retryAfter) throws Exception {
        FakeTime time = new FakeTime();
        CountDownLatch processingStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger processingCalls = new AtomicInteger();
        Sleeper controlledProcessing = millis -> {
            assertEquals(100, millis);
            processingCalls.incrementAndGet();
            processingStarted.countDown();
            // Hold the only capacity permit until the rejected response is observed.
            release.await();
        };

        RetryLabServer server = new RetryLabServer(new ServerMode.Capacity(1, 100, retryAfter),
                0, time, controlledProcessing);
        server.start();

        try (HttpClient client = HttpClient.newHttpClient()) {
            var accepted = client.sendAsync(request(server), HttpResponse.BodyHandlers.ofString());
            try {
                assertTrue(processingStarted.await(10, TimeUnit.SECONDS));
                HttpResponse<String> rejected = client.send(request(server),
                        HttpResponse.BodyHandlers.ofString());

                assertEquals(503, rejected.statusCode());
                assertEquals(retryAfter == null ? null : retryAfter.toString(),
                        rejected.headers().firstValue("Retry-After").orElse(null));
                assertEquals(1, processingCalls.get());
                assertTrue(!accepted.isDone());
                assertEquals(List.of(new RequestBuckets.Bucket(0, 2, 1)),
                        server.requestBuckets());
            } finally {
                release.countDown();
            }
            assertEquals(200, accepted.get(10, TimeUnit.SECONDS).statusCode());
            assertEquals(1, processingCalls.get());
        } finally {
            release.countDown();
            server.stop();
        }
    }

    private static HttpRequest request(RetryLabServer server) {
        return HttpRequest.newBuilder(URI.create(
                        "http://127.0.0.1:" + server.getPort() + "/simulate"))
                .timeout(Duration.ofSeconds(10)).GET().build();
    }
}
