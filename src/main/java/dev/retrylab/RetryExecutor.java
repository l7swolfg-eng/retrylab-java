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
        NON_RETRYABLE_FAILURE,
        RETRY_BUDGET_EXHAUSTED,
        CIRCUIT_OPEN
    }

    // Exactly one of statusCode and exception is present for each actual attempt.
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
            return history.isEmpty() ? null : history.getLast().statusCode();
        }

        public IOException exception() {
            return history.isEmpty() ? null : history.getLast().exception();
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
    private final RetryBudget budget;
    private final CircuitBreaker breaker;

    public RetryExecutor(HttpClient client) {
        this(client, Clock.system(), Sleeper.system());
    }

    public RetryExecutor(HttpClient client, Clock clock, Sleeper sleeper) {
        this(client, clock, sleeper, null, null);
    }

    public RetryExecutor(HttpClient client, Clock clock, Sleeper sleeper,
                         RetryBudget budget, CircuitBreaker breaker) {
        this(request -> client.send(request, HttpResponse.BodyHandlers.ofString()),
                clock, sleeper, budget, breaker);
        Objects.requireNonNull(client);
    }

    RetryExecutor(Sender sender, Clock clock, Sleeper sleeper) {
        this(sender, clock, sleeper, null, null);
    }

    RetryExecutor(Sender sender, Clock clock, Sleeper sleeper,
                  RetryBudget budget, CircuitBreaker breaker) {
        this.sender = Objects.requireNonNull(sender);
        this.clock = Objects.requireNonNull(clock);
        this.sleeper = Objects.requireNonNull(sleeper);
        this.budget = budget;
        this.breaker = breaker;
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
        String body = null;

        try {
            for (int number = 1; ; number++) {
                if (number > 1 && delayBefore > 0) {
                    sleeper.sleep(delayBefore);
                }

                // Check admission after waiting and before spending any retry credit.
                CircuitBreaker.Permit permit = breaker == null ? null
                        : breaker.tryAcquire().orElse(null);
                if (breaker != null && permit == null) {
                    return result(Outcome.CIRCUIT_OPEN, body, start, history);
                }

                HttpResponse<String> response = null;
                IOException failure = null;
                try (permit) {
                    if (budget != null) {
                        if (number == 1) {
                            budget.onOriginalRequest();
                        } else if (!budget.trySpendRetry()) {
                            return result(Outcome.RETRY_BUDGET_EXHAUSTED, body, start, history);
                        }
                    }

                    try {
                        response = sender.send(request);
                    } catch (IOException e) {
                        failure = e;
                    }

                    if (permit != null) {
                        permit.complete(classify(response, failure));
                    }
                }

                Integer status = response == null ? null : response.statusCode();
                body = response == null ? null : response.body();
                String retryAfter = response == null ? null
                        : response.headers().firstValue("Retry-After").orElse(null);

                history.add(new Attempt(number, status, failure, delayBefore, retryAfter));

                if (isSuccess(status)) {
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

    private static CircuitBreaker.Signal classify(HttpResponse<String> response, IOException failure) {
        if (failure != null) {
            return CircuitBreaker.Signal.RETRYABLE_FAILURE;
        }
        int status = response.statusCode();
        if (isSuccess(status)) {
            return CircuitBreaker.Signal.SUCCESS;
        }
        // Server health is independent of whether the particular request is safe to retry.
        return RetryPolicy.isRetryableStatus(status)
                ? CircuitBreaker.Signal.RETRYABLE_FAILURE
                : CircuitBreaker.Signal.NON_RETRYABLE_FAILURE;
    }

    private static boolean isSuccess(Integer status) {
        return status != null && status >= 200 && status < 300;
    }

    private Result result(
            Outcome outcome, String body, long start, List<Attempt> history
    ) {
        long elapsed = TimeUnit.NANOSECONDS.toMillis(clock.nanoTime() - start);
        return new Result(outcome, body, elapsed, history);
    }
}
