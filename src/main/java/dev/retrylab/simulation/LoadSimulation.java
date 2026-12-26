package dev.retrylab.simulation;

import dev.retrylab.protection.CircuitBreaker;
import dev.retrylab.protection.RetryBudget;
import dev.retrylab.retry.ExponentialBackoffStrategy;
import dev.retrylab.retry.ExponentialJitterStrategy;
import dev.retrylab.retry.FixedDelayStrategy;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.RetryPolicy;
import dev.retrylab.retry.RetryReport;
import dev.retrylab.retry.RetryStrategy;
import dev.retrylab.server.RetryLabServer;
import dev.retrylab.server.ServerMode;
import dev.retrylab.time.Clock;
import dev.retrylab.time.RunTimeline;
import dev.retrylab.time.Sleeper;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Runs individual requests or concurrent local experiments with fresh per-run state. */
public final class LoadSimulation {
    private LoadSimulation() {
    }

    /**
     * Executes the standalone client scenario and prints its request history.
     * @param request HTTP request to send
     * @param mode single-client delay mode
     * @param attempts maximum sends including the original
     * @param cap optional upper bound on each wait in milliseconds
     * @param out normal output stream
     * @param err diagnostic stream
     * @return true only if the final response was successful
     * @throws InterruptedException if the calling thread is interrupted
     * @throws IllegalArgumentException if the mode or retry limits are invalid
     */
    public static boolean runClient(HttpRequest request, String mode, int attempts,
                                    OptionalLong cap, PrintStream out, PrintStream err)
            throws InterruptedException {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            return runClient(new RetryExecutor(client), request, mode, attempts, cap, out, err);
        }
    }

    /**
     * Applies the selected standalone delay and policy to an injected HTTP executor.
     * @param executor transport and retry engine for this request
     * @param request HTTP request to send
     * @param mode single-client delay mode
     * @param attempts maximum sends including the original
     * @param cap optional upper bound on each wait in milliseconds
     * @param out normal output stream
     * @param err diagnostic stream
     * @return true on success, false for any other terminal outcome
     * @throws InterruptedException if the calling thread is interrupted
     * @throws IllegalArgumentException if the mode or retry limits are invalid
     */
    public static boolean runClient(RetryExecutor executor, HttpRequest request, String mode,
                                    int attempts, OptionalLong cap, PrintStream out, PrintStream err)
            throws InterruptedException {
        RetryStrategy strategy = switch (mode) {
            case "none" -> new FixedDelayStrategy(0);
            case "fixed" -> new FixedDelayStrategy(1000);
            case "exponential" -> new ExponentialBackoffStrategy(1000);
            default -> throw new IllegalArgumentException("Unknown strategy: " + mode);
        };
        RetryPolicy policy = new RetryPolicy(attempts, cap.orElse(RetryPolicy.DEFAULT_MAX_DELAY_MILLIS));
        RetryExecutor.Result result = executor.execute(request, strategy, policy);
        RetryReport.printClient(result, out, err);
        return result.outcome() == RetryExecutor.Outcome.SUCCESS;
    }

    /** Selects the delay algorithm used by every client in a strategy run. */
    public enum Strategy {
        /** Use the same wait before every retry. */
        FIXED,
        /** Double the delay up to the strategy ceiling. */
        EXPONENTIAL,
        /** Sample a seeded delay inside the exponential envelope. */
        JITTER;

        RetryStrategy create(long initialDelayMillis, long seed) {
            return switch (this) {
                case FIXED -> new FixedDelayStrategy(initialDelayMillis);
                case EXPONENTIAL -> new ExponentialBackoffStrategy(initialDelayMillis);
                case JITTER -> new ExponentialJitterStrategy(initialDelayMillis, new Random(seed));
            };
        }
    }

    /**
     * Fixes the offered traffic, server, retry policy and optional shared guards for a comparison.
     * @param clients logical requests scheduled per experiment
     * @param serverMode server limits outside any outage
     * @param policy attempt and delay limits
     * @param initialDelayMillis starting backoff in milliseconds
     * @param seed base seed for per-client jitter
     * @param runs number of repetitions per strategy
     * @param budget optional shared retry credits, null to disable
     * @param breaker optional shared breaker settings, null to disable
     * @param outage arrival schedule and failure window, or null for a burst
     */
    public record Config(int clients, ServerMode.Capacity serverMode, RetryPolicy policy,
                         long initialDelayMillis, long seed, int runs,
                         RetryBudget.Config budget, CircuitBreaker.Config breaker,
                         OutageScenario outage) {
        Config(int clients, ServerMode.Capacity serverMode, RetryPolicy policy,
               long initialDelayMillis, long seed, int runs,
               RetryBudget.Config budget, CircuitBreaker.Config breaker) {
            this(clients, serverMode, policy, initialDelayMillis, seed, runs, budget, breaker, null);
        }

        /**
         * Configures an unprotected burst with no outage.
         * @param clients number of scheduled logical clients
         * @param serverMode server capacity and processing settings
         * @param policy retry eligibility and limits
         * @param initialDelayMillis starting backoff in milliseconds
         * @param seed base seed for deterministic per-client jitter
         * @param runs number of repetitions per strategy
         * @throws IllegalArgumentException if a count is not positive or the delay is negative
         */
        public Config(int clients, ServerMode.Capacity serverMode, RetryPolicy policy,
                      long initialDelayMillis, long seed, int runs) {
            this(clients, serverMode, policy, initialDelayMillis, seed, runs, null, null);
        }

        /**
         * Checks that the client count agrees with the traffic schedule.
         * @param clients number of scheduled logical clients
         * @param serverMode server capacity and processing settings
         * @param policy retry eligibility and limits
         * @param initialDelayMillis starting backoff in milliseconds
         * @param seed base seed for deterministic per-client jitter
         * @param runs number of repetitions per strategy
         * @param budget shared retry credits, or null to disable
         * @param breaker shared circuit, or null to disable
         * @param outage outage scenario, or null for a burst
         * @throws IllegalArgumentException if counts, delay or arrival schedule are inconsistent
         */
        public Config {
            if (clients < 1 || runs < 1 || initialDelayMillis < 0) {
                throw new IllegalArgumentException("Clients and runs must be positive; delay cannot be negative");
            }
            Objects.requireNonNull(serverMode);
            Objects.requireNonNull(policy);
            if (outage != null && clients != outage.schedule().clientCount()) {
                throw new IllegalArgumentException("Outage clients must match the arrival schedule");
            }
        }

        /**
         * Supplies the send limit for exported configuration metadata.
         * @return the attempt limit including the original
         */
        public int maxAttempts() {
            return policy.maxAttempts();
        }

        /**
         * Supplies the effective wait ceiling for reports.
         * @return the per-retry cap in milliseconds
         */
        public long maxDelayMillis() {
            return policy.maxDelayMillis();
        }

        /**
         * Describes the shared budget for the console.
         * @return the configured credits or the disabled label
         */
        public String budgetDescription() {
            return budget == null ? "disabled" : budget.toString();
        }

        /**
         * Describes the failure window for the console.
         * @return the configured thresholds or the disabled label
         */
        public String breakerDescription() {
            return breaker == null ? "disabled" : breaker.toString();
        }

        /**
         * Exposes the refill rate without coupling reports to the budget type.
         * @return credits per original, or null when disabled
         */
        public Double budgetRatio() {
            return budget == null ? null : budget.ratio();
        }

        /**
         * Identifies the initial retry reserve.
         * @return the token limit, or null when disabled
         */
        public Integer budgetCapacity() {
            return budget == null ? null : budget.capacity();
        }

        /**
         * Identifies the threshold for opening the circuit.
         * @return the percentage, or null when disabled
         */
        public Double failureRatePercent() {
            return breaker == null ? null : breaker.failureRatePercent();
        }

        /**
         * Identifies the number of completed calls in the breaker sample.
         * @return the sample size, or null when disabled
         */
        public Integer windowSize() {
            return breaker == null ? null : breaker.windowSize();
        }

        /**
         * Specifies when a trial request may be admitted.
         * @return the cooldown in milliseconds, or null when disabled
         */
        public Long cooldownMillis() {
            return breaker == null ? null : breaker.cooldownMillis();
        }
    }

    /**
     * Pairs the ordered per-run snapshots for a strategy with their per-metric medians.
     * @param strategy delay algorithm
     * @param runs independent measurements in run order
     * @param median per-metric medians for these runs
     */
    public record StrategySummary(Strategy strategy, List<SimulationMetrics> runs,
                                  SimulationSummary median) {
        /**
         * Freezes the run order so the median and the raw reports refer to the same runs.
         * @param strategy strategy used for every run
         * @param runs independent measurements of one strategy
         * @param median per-metric medians of the supplied runs
         */
        public StrategySummary {
            runs = List.copyOf(runs);
        }
    }

    /**
     * Runs each strategy with fresh server and guard state per repetition.
     * @param config settings shared by the runs
     * @param strategies ordered delay algorithms to compare
     * @return immutable per-strategy summaries in the supplied order
     * @throws IOException if the server or a worker fails
     * @throws InterruptedException if the calling thread is interrupted
     */
    public static List<StrategySummary> compare(Config config, List<Strategy> strategies)
            throws IOException, InterruptedException {
        List<StrategySummary> summaries = new ArrayList<>();
        for (Strategy strategy : strategies) {
            List<SimulationMetrics> runs = new ArrayList<>();
            for (int run = 0; run < config.runs(); run++) {
                runs.add(runOnce(config, strategy, run));
            }
            summaries.add(new StrategySummary(strategy, runs, SimulationSummary.median(runs)));
        }
        return List.copyOf(summaries);
    }

    static HttpClient createHttpClient(ExecutorService network) {
        // The local JDK HTTP server cannot negotiate HTTP/2.
        return HttpClient.newBuilder().executor(network)
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    static SimulationMetrics runOnce(Config config, Strategy strategy, int runIndex)
            throws IOException, InterruptedException {
        if (runIndex < 0 || runIndex >= config.runs()) {
            throw new IllegalArgumentException("Run index outside configured runs");
        }

        Clock clock = Clock.system();
        Sleeper sleeper = Sleeper.system();
        RunTimeline timeline = new RunTimeline(clock);
        ServerMode mode = config.outage() == null ? config.serverMode()
                : new ServerMode.Outage(config.serverMode(), config.outage().window());
        RetryLabServer server = new RetryLabServer(mode, 0, clock, sleeper, timeline);
        server.start();
        try (ExecutorService network = Executors.newVirtualThreadPerTaskExecutor();
             HttpClient client = createHttpClient(network);
             ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofMillis(config.serverMode().processingMillis())
                            .plusSeconds(10))
                    .GET().build();

            // Guards are shared by every client in this run, never by another run.
            RetryBudget budget = config.budget() == null ? null : new RetryBudget(config.budget());
            CircuitBreaker breaker = config.breaker() == null ? null
                    : new CircuitBreaker(config.breaker(), clock);
            RetryExecutor executor = new RetryExecutor(client, clock, sleeper, budget, breaker);
            List<SimulationMetrics.ClientCompletion> completions = runClients(config, strategy,
                    runIndex, executor, request, workers, timeline, sleeper);
            return SimulationMetrics.from(completions, server.requestBuckets(),
                    config.outage(), server.outageRequestsReceived());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            server.stop();
        }
    }

    private static List<SimulationMetrics.ClientCompletion> runClients(
            Config config, Strategy strategy, int runIndex, RetryExecutor executor,
            HttpRequest request, ExecutorService workers, RunTimeline timeline, Sleeper sleeper
    ) throws IOException, InterruptedException {
        CountDownLatch ready = new CountDownLatch(config.clients());
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<SimulationMetrics.ClientCompletion>> futures = new ArrayList<>();

        // Allocate seeds in client-index order before scheduling can reorder work.
        SplittableRandom seeds = new SplittableRandom(config.seed() + runIndex);
        try {
            if (config.outage() == null) {
                for (int i = 0; i < config.clients(); i++) {
                    RetryStrategy clientStrategy = strategy.create(
                            config.initialDelayMillis(), seeds.nextLong());
                    futures.add(workers.submit(() -> {
                        ready.countDown();
                        startGate.await();
                        return executeClient(executor, request, clientStrategy,
                                config.policy(), timeline, 0);
                    }));
                }

                // Everyone is parked at the same gate before the shared start timestamp.
                ready.await();
                timeline.start();
                startGate.countDown();
            } else {
                ArrivalSchedule schedule = config.outage().schedule();
                timeline.start();
                for (int i = 0; i < schedule.clientCount(); i++) {
                    RetryStrategy clientStrategy = strategy.create(
                            config.initialDelayMillis(), seeds.nextLong());
                    long arrival = schedule.offsetMillis(i);
                    schedule.awaitArrival(i, timeline, sleeper);
                    // Submit independently of earlier clients: this is open-loop traffic.
                    futures.add(workers.submit(() -> executeClient(executor, request,
                            clientStrategy, config.policy(), timeline, arrival)));
                }
            }

            List<SimulationMetrics.ClientCompletion> completions = new ArrayList<>();
            for (Future<SimulationMetrics.ClientCompletion> future : futures) {
                completions.add(future.get());
            }
            return List.copyOf(completions);
        } catch (ExecutionException e) {
            throw new IOException("Simulation client failed", e.getCause());
        } finally {
            // Cancellation must also release workers waiting before the start gate.
            workers.shutdownNow();
            startGate.countDown();
        }
    }

    private static SimulationMetrics.ClientCompletion executeClient(
            RetryExecutor executor, HttpRequest request, RetryStrategy strategy,
            RetryPolicy policy, RunTimeline timeline, long arrivalMillis
    ) throws InterruptedException {
        RetryExecutor.Result result = executor.execute(request, strategy, policy);
        return new SimulationMetrics.ClientCompletion(result.attempts(), result.outcome(),
                arrivalMillis, timeline.elapsedMillis());
    }
}
