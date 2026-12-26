package dev.retrylab.retry;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.time.Clock;
import dev.retrylab.time.Sleeper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Executes a logical HTTP request and retains only attempts that reached the transport. */
public final class RetryExecutor {
    /** Distinguishes success from terminal failures and admission denials. */
    public enum Outcome {
        /** The request succeeded. */
        SUCCESS,
        /** The last allowed attempt still failed transiently. */
        RETRIES_EXHAUSTED,
        /** The response is not a transient service failure. */
        NON_RETRYABLE_FAILURE,
        /** There was no credit for another retry. */
        RETRY_BUDGET_EXHAUSTED,
        /** The breaker denied the next send, including a possible original. */
        CIRCUIT_OPEN
    }

    /**
     * Captures the response or transport error and the delay preceding one send.
     * @param number one-based send number
     * @param statusCode response code, or null after an I/O failure
     * @param exception I/O failure, or null on an HTTP response
     * @param delayBeforeMillis preceding wait in milliseconds
     * @param retryAfter raw server hint, or null when absent
     */
    public record Attempt(
            int number,
            Integer statusCode,
            IOException exception,
            long delayBeforeMillis,
            String retryAfter
    ) {
    }

    /**
     * Preserves the terminal outcome, last body and ordered history of one logical request.
     * @param outcome terminal outcome
     * @param body last response body, or null if unavailable
     * @param elapsedMillis total duration in milliseconds
     * @param history immutable sequence of actual attempts
     */
    public record Result(
            Outcome outcome,
            String body,
            long elapsedMillis,
            List<Attempt> history
    ) {
        /**
         * Freezes the attempt history so later sends cannot change this result.
         * @param outcome reason the request ended
         * @param body last response body, or null if unavailable
         * @param elapsedMillis elapsed milliseconds since the start
         * @param history attempts in send order
         */
        public Result {
            history = List.copyOf(history);
        }

        /**
         * Counts actual sends rather than denied admissions.
         * @return the size of the attempt history
         */
        public int attempts() {
            return history.size();
        }

        /**
         * Inspects the most recent send.
         * @return the HTTP status, or null after a transport error or without a send
         */
        public Integer statusCode() {
            return history.isEmpty() ? null : history.getLast().statusCode();
        }

        /**
         * Distinguishes an I/O failure from an HTTP response.
         * @return the last send’s exception, or null if absent
         */
        public IOException exception() {
            return history.isEmpty() ? null : history.getLast().exception();
        }
    }

    /** Sends one HTTP request without handling retry delays or timing. */
    @FunctionalInterface
    public interface Sender {
        /**
         * Performs one physical HTTP attempt without applying any retry logic.
         * @param request request for a single attempt
         * @return the HTTP response with its decoded text body
         * @throws IOException if the transport fails
         * @throws InterruptedException if the calling thread is interrupted
         */
        HttpResponse<String> send(HttpRequest request)
                throws IOException, InterruptedException;
    }

    private final Sender sender;
    private final Clock clock;
    private final Sleeper sleeper;
    private final RetryBudget budget;
    private final CircuitBreaker breaker;

    /**
     * Uses system time and real waits without a retry budget or circuit breaker.
     * @param client HTTP client used for each attempt
     */
    public RetryExecutor(HttpClient client) {
        this(client, Clock.system(), Sleeper.system());
    }

    /**
     * Uses the supplied timing sources without shared guards.
     * @param client HTTP client used for each attempt
     * @param clock wall time for Retry-After and monotonic time for elapsed durations
     * @param sleeper interruptible wait between attempts
     */
    public RetryExecutor(HttpClient client, Clock clock, Sleeper sleeper) {
        this(client, clock, sleeper, null, null);
    }

    /**
     * Shares the supplied timing and admission controls across requests.
     * @param client HTTP client used for each attempt
     * @param clock wall time for Retry-After and monotonic time for elapsed durations
     * @param sleeper interruptible wait between attempts
     * @param budget shared retry credits, or null to disable
     * @param breaker shared circuit, or null to disable
     */
    public RetryExecutor(HttpClient client, Clock clock, Sleeper sleeper,
                         RetryBudget budget, CircuitBreaker breaker) {
        this(request -> client.send(request, HttpResponse.BodyHandlers.ofString()),
                clock, sleeper, budget, breaker);
        Objects.requireNonNull(client);
    }

    /**
     * Uses a custom HTTP transport with independently controlled timing.
     * @param sender transport for a single HTTP attempt
     * @param clock wall time for Retry-After and monotonic time for elapsed durations
     * @param sleeper interruptible wait between attempts
     */
    public RetryExecutor(Sender sender, Clock clock, Sleeper sleeper) {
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

    /**
     * Applies admission checks and backoff until a single logical request terminates.
     * @param request HTTP request to send
     * @param strategy delay algorithm
     * @param policy retry eligibility and limits
     * @return the final outcome and immutable history of actual sends
     * @throws InterruptedException if the calling thread is interrupted
     * @throws IllegalArgumentException if a strategy proposes a negative delay
     */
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

                try (permit) {
                    if (!admitBudget(number)) {
                        return result(Outcome.RETRY_BUDGET_EXHAUSTED, body, start, history);
                    }
                    body = sendAttempt(request, permit, number, delayBefore, history);
                }

                Attempt attempt = history.getLast();
                Integer status = attempt.statusCode();
                if (isSuccess(status)) {
                    return result(Outcome.SUCCESS, body, start, history);
                }

                if (!canRetry(request, policy, attempt)) {
                    return result(Outcome.NON_RETRYABLE_FAILURE, body, start, history);
                }
                if (!policy.hasAttemptsRemaining(number)) {
                    return result(Outcome.RETRIES_EXHAUSTED, body, start, history);
                }

                // The first failed attempt precedes retry number one.
                delayBefore = policy.delayMillis(
                        strategy.delayMillis(number), attempt.retryAfter(), clock.now()
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private boolean admitBudget(int number) {
        if (budget == null) {
            return true;
        }
        if (number == 1) {
            budget.onOriginalRequest();
            return true;
        }
        return budget.trySpendRetry();
    }

    private String sendAttempt(HttpRequest request, CircuitBreaker.Permit permit, int number,
                               long delayBefore, List<Attempt> history) throws InterruptedException {
        HttpResponse<String> response = null;
        IOException failure = null;
        try {
            response = sender.send(request);
        } catch (IOException e) {
            failure = e;
        }
        if (permit != null) {
            permit.complete(classify(response, failure));
        }

        Integer status = response == null ? null : response.statusCode();
        String retryAfter = response == null ? null
                : response.headers().firstValue("Retry-After").orElse(null);
        history.add(new Attempt(number, status, failure, delayBefore, retryAfter));
        return response == null ? null : response.body();
    }

    private static boolean canRetry(HttpRequest request, RetryPolicy policy, Attempt attempt) {
        return attempt.exception() != null
                ? policy.isRetryable(request, attempt.exception())
                : policy.isRetryable(request, attempt.statusCode());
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
