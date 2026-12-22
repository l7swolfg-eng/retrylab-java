package dev.retrylab;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public class RetryExecutor {
    public enum Outcome {
        SUCCESS,
        RETRIES_EXHAUSTED,
        NON_RETRYABLE_FAILURE
    }

    // Exactly one of statusCode and exception is present for each attempt.
    public record Attempt(
            int number,
            Integer statusCode,
            IOException exception,
            long delayBeforeMillis,
            String retryAfter
    ) {
    }

    public record Result(
            Outcome outcome,
            String body,
            long elapsedMillis,
            List<Attempt> history
    ) {
        public Result {
            history = List.copyOf(history);
        }

        public int attempts() {
            return history.size();
        }

        public Integer statusCode() {
            return history.getLast().statusCode();
        }

        public IOException exception() {
            return history.getLast().exception();
        }
    }

    // A transport seam allows tests to script failures without real network errors.
    @FunctionalInterface
    interface Sender {
        HttpResponse<String> send(HttpRequest request)
                throws IOException, InterruptedException;
    }

    private final Sender sender;
    private final Clock clock;
    private final Sleeper sleeper;

    public RetryExecutor(HttpClient client) {
        this(client, Clock.system(), Sleeper.system());
    }

    public RetryExecutor(HttpClient client, Clock clock, Sleeper sleeper) {
        this(request -> client.send(request, HttpResponse.BodyHandlers.ofString()),
                clock, sleeper);
        Objects.requireNonNull(client);
    }

    RetryExecutor(Sender sender, Clock clock, Sleeper sleeper) {
        this.sender = Objects.requireNonNull(sender);
        this.clock = Objects.requireNonNull(clock);
        this.sleeper = Objects.requireNonNull(sleeper);
    }

    public Result execute(
            HttpRequest request,
            RetryStrategy strategy,
            RetryPolicy policy
    ) throws InterruptedException {
        Objects.requireNonNull(request);
        Objects.requireNonNull(strategy);
        Objects.requireNonNull(policy);

        long start = clock.nanoTime();
        List<Attempt> history = new ArrayList<>();
        long delayBefore = 0;

        try {
            for (int number = 1; ; number++) {
                if (number > 1 && delayBefore > 0) {
                    sleeper.sleep(delayBefore);
                }

                HttpResponse<String> response = null;
                IOException failure = null;
                try {
                    response = sender.send(request);
                } catch (IOException e) {
                    failure = e;
                }

                Integer status = response == null ? null : response.statusCode();
                String body = response == null ? null : response.body();
                String retryAfter = response == null ? null
                        : response.headers().firstValue("Retry-After").orElse(null);

                history.add(new Attempt(number, status, failure, delayBefore, retryAfter));

                if (status != null && status >= 200 && status < 300) {
                    return result(Outcome.SUCCESS, body, start, history);
                }

                boolean retryable = failure != null
                        ? policy.isRetryable(request, failure)
                        : policy.isRetryable(request, status);

                if (!retryable) {
                    return result(Outcome.NON_RETRYABLE_FAILURE, body, start, history);
                }
                if (!policy.hasAttemptsRemaining(number)) {
                    return result(Outcome.RETRIES_EXHAUSTED, body, start, history);
                }

                // The first failed attempt precedes retry number one.
                delayBefore = policy.delayMillis(
                        strategy.delayMillis(number), retryAfter, clock.now()
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private Result result(
            Outcome outcome, String body, long start, List<Attempt> history
    ) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(clock.nanoTime() - start);
        return new Result(outcome, body, elapsed, history);
    }
}
