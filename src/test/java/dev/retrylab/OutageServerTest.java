package dev.retrylab;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OutageServerTest {
    @Test
    void outageWindowIsHalfOpenAndMustFitInsideTrafficDuration() {
        OutageWindow window = new OutageWindow(125, 275);
        assertTrue(!window.contains(124));
        assertTrue(window.contains(125));
        assertTrue(window.contains(274));
        assertTrue(!window.contains(275));

        assertThrows(IllegalArgumentException.class, () -> new OutageWindow(-1, 100));
        assertThrows(IllegalArgumentException.class, () -> new OutageWindow(100, 100));
        assertThrows(IllegalArgumentException.class, () ->
                new OutageScenario(new ArrivalSchedule(10, 200), window));
        assertEquals(window, new OutageScenario(new ArrivalSchedule(10, 275), window).window());
    }

    @Test
    void serverCountsExactOutageReceiptsWithSharedOriginAndNoProcessingDelay() throws Exception {
        FakeTime time = new FakeTime();
        RunTimeline timeline = new RunTimeline(time);
        AtomicInteger processed = new AtomicInteger();
        RetryLabServer server = new RetryLabServer(
                new ServerMode.Outage(new ServerMode.Capacity(1, 100, 2L),
                        new OutageWindow(125, 275)),
                0, time, millis -> {
                    assertEquals(100, millis);
                    processed.incrementAndGet();
                }, timeline);

        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            // Server setup time must not shift the simulation's outage window or buckets.
            time.advance(1000);
            timeline.start();
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofSeconds(10)).GET().build();

            time.advance(124);
            assertEquals(200, send(client, request).statusCode());
            time.advance(1);
            HttpResponse<String> rejected = send(client, request);
            assertEquals(503, rejected.statusCode());
            assertEquals("2", rejected.headers().firstValue("Retry-After").orElse(null));
            time.advance(149);
            assertEquals(503, send(client, request).statusCode());
            time.advance(1);
            assertEquals(200, send(client, request).statusCode());

            assertEquals(2, processed.get());
            assertEquals(2, server.outageRequestsReceived());
            assertEquals(List.of(new RequestBuckets.Bucket(1, 2, 1),
                    new RequestBuckets.Bucket(2, 2, 1)), server.requestBuckets());
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
