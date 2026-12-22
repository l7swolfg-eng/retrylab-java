package dev.retrylab;

import javax.net.ssl.SSLSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;

record TestResponse(
        HttpRequest request,
        int statusCode,
        String body,
        HttpHeaders headers
) implements HttpResponse<String> {
    static TestResponse of(HttpRequest request, int status, String retryAfter) {
        Map<String, List<String>> headers = retryAfter == null
                ? Map.of()
                : Map.of("Retry-After", List.of(retryAfter));
        return new TestResponse(request, status, "Test response",
                HttpHeaders.of(headers, (name, value) -> true));
    }

    @Override
    public Optional<HttpResponse<String>> previousResponse() {
        return Optional.empty();
    }

    @Override
    public Optional<SSLSession> sslSession() {
        return Optional.empty();
    }

    @Override
    public URI uri() {
        return request.uri();
    }

    @Override
    public HttpClient.Version version() {
        return HttpClient.Version.HTTP_1_1;
    }
}
