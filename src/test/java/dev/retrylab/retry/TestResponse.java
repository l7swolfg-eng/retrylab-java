package dev.retrylab.retry;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.net.ssl.SSLSession;

/**
 * Supplies HTTP results for retry tests without opening a connection.
 * @param request request that produced the response
 * @param statusCode HTTP status returned to the executor
 * @param body response text
 * @param headers simulated server headers
 */
public record TestResponse(
        HttpRequest request,
        int statusCode,
        String body,
        HttpHeaders headers
) implements HttpResponse<String> {
    /**
     * Creates a response with an optional server-suggested delay.
     * @param request request being answered
     * @param status HTTP status to simulate
     * @param retryAfter raw header value, or null to omit the header
     * @return the scripted response
     */
    public static TestResponse of(HttpRequest request, int status, String retryAfter) {
        Map<String, List<String>> headers = retryAfter == null
                ? Map.of()
                : Map.of("Retry-After", List.of(retryAfter));
        return new TestResponse(request, status, "Test response",
                HttpHeaders.of(headers, (name, value) -> true));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<HttpResponse<String>> previousResponse() {
        return Optional.empty();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<SSLSession> sslSession() {
        return Optional.empty();
    }

    /** {@inheritDoc} */
    @Override
    public URI uri() {
        return request.uri();
    }

    /** {@inheritDoc} */
    @Override
    public HttpClient.Version version() {
        return HttpClient.Version.HTTP_1_1;
    }
}
