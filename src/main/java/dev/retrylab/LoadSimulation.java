package dev.retrylab;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class LoadSimulation {
    private LoadSimulation() {
    }

    public enum Strategy {
        FIXED, EXPONENTIAL, JITTER;

        RetryStrategy create(long initialDelayMillis, long seed) {
            return switch (this) {
                case FIXED -> new FixedDelayStrategy(initialDelayMillis);
                case EXPONENTIAL -> new ExponentialBackoffStrategy(initialDelayMillis);
                case JITTER -> new ExponentialJitterStrategy(initialDelayMillis, new Random(seed));
            };
        }
    }

    public record Config(int clients, ServerMode.Capacity serverMode, RetryPolicy policy,
                         long initialDelayMillis, long seed, int runs) {
        public Config {
            if (clients < 1 || runs < 1 || initialDelayMillis < 0) {
                throw new IllegalArgumentException("Clients and runs must be positive; delay cannot be negative");
            }
            Objects.requireNonNull(serverMode);
            Objects.requireNonNull(policy);
        }
    }

    public record StrategySummary(Strategy strategy, List<SimulationMetrics> runs,
                                  SimulationSummary median) {
        public StrategySummary {
            runs = List.copyOf(runs);
        }
    }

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

    public static SimulationMetrics runOnce(Config config, Strategy strategy, int runIndex)
            throws IOException, InterruptedException {
        if (runIndex < 0 || runIndex >= config.runs()) {
            throw new IllegalArgumentException("Run index outside configured runs");
        }

        RetryLabServer server = new RetryLabServer(config.serverMode(), 0);
        server.start();
        try (ExecutorService network = Executors.newVirtualThreadPerTaskExecutor();
             HttpClient client = createHttpClient(network);
             ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofMillis(config.serverMode().processingMillis())
                            .plusSeconds(10))
                    .GET().build();

            Clock clock = Clock.system();
            RetryExecutor executor = new RetryExecutor(client, clock, Sleeper.system());
            CountDownLatch ready = new CountDownLatch(config.clients());
            CountDownLatch startGate = new CountDownLatch(1);
            AtomicLong startNanos = new AtomicLong();
            List<Future<SimulationMetrics.ClientCompletion>> futures = new ArrayList<>();

            // Allocate seeds in client-index order before scheduling can reorder work.
            SplittableRandom seeds = new SplittableRandom(config.seed() + runIndex);
            try {
                for (int i = 0; i < config.clients(); i++) {
                    RetryStrategy clientStrategy = strategy.create(
                            config.initialDelayMillis(), seeds.nextLong());
                    futures.add(workers.submit(() -> {
                        ready.countDown();
                        startGate.await();

                        RetryExecutor.Result result = executor.execute(request, clientStrategy,
                                config.policy());
                        long completion = TimeUnit.NANOSECONDS.toMillis(
                                clock.nanoTime() - startNanos.get());
                        return new SimulationMetrics.ClientCompletion(result.attempts(),
                                result.outcome() == RetryExecutor.Outcome.SUCCESS, completion);
                    }));
                }

                // Everyone is parked at the same gate before the shared start timestamp.
                ready.await();
                startNanos.set(clock.nanoTime());
                startGate.countDown();

                List<SimulationMetrics.ClientCompletion> completions = new ArrayList<>();
                for (Future<SimulationMetrics.ClientCompletion> future : futures) {
                    completions.add(future.get());
                }
                return SimulationMetrics.from(completions, server.requestBuckets());
            } catch (ExecutionException e) {
                throw new IOException("Simulation client failed", e.getCause());
            } finally {
                // Cancellation must also release workers waiting before the start gate.
                workers.shutdownNow();
                startGate.countDown();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            server.stop();
        }
    }
}
