package dev.retrylab.server;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class RetryLabServerTest {
    @Test
    void startsOnEphemeralPortAndServesIndependentEndpoints() throws Exception {
        RetryLabServer server = new RetryLabServer(1, 0);
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertTrue(server.getPort() > 0);
            assertEquals(200, send(client, server, "/health", "GET").statusCode());
            assertEquals(405, send(client, server, "/simulate", "POST").statusCode());
            assertEquals(503, send(client, server, "/simulate", "GET").statusCode());
            HttpResponse<String> success = send(client, server, "/simulate", "GET");
            assertEquals(200, success.statusCode());
            assertTrue(success.body().contains("Attempt 2"));
            assertThrows(IllegalStateException.class, server::start);
        } finally {
            server.stop();
            server.stop();
        }
        assertThrows(IllegalStateException.class, server::getPort);
    }

    @Test
    void restartingResetsTheFailureCounter() throws Exception {
        RetryLabServer server = new RetryLabServer(1, 0);
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (int i = 0; i < 2; i++) {
                server.start();
                try {
                    assertEquals(503, send(client, server, "/simulate", "GET").statusCode());
                    assertEquals(200, send(client, server, "/simulate", "GET").statusCode());
                } finally {
                    server.stop();
                }
            }
        }
    }

    @Test
    void validatesServerConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new RetryLabServer(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new RetryLabServer(1, -1));
        assertThrows(IllegalArgumentException.class, () -> new RetryLabServer(1, 65536));
    }

    private static HttpResponse<String> send(
            HttpClient client, RetryLabServer server, String path, String method
    ) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getPort() + path))
                .timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
