package dev.retrylab;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Arrays;

public class RetryComparison {
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length > 0 && args[0].equals("simulate")) {
            return SimulationCli.run(Arrays.copyOfRange(args, 1, args.length), out, err);
        }
        return run(args, out, err, new RetryExecutor(HttpClient.newHttpClient()));
    }

    static int run(String[] args, PrintStream out, PrintStream err,
                   RetryExecutor executor) {
        if (args.length != 0 && args.length != 3 && args.length != 4) {
            printUsage(err);
            return 2;
        }

        int failures = 2;
        int maxAttempts = 3;
        long initialDelayMillis = 1000;
        long maxDelayMillis = RetryPolicy.DEFAULT_MAX_DELAY_MILLIS;

        RetryPolicy policy;
        try {
            if (args.length >= 3) {
                failures = Integer.parseInt(args[0]);
                maxAttempts = Integer.parseInt(args[1]);
                initialDelayMillis = Long.parseLong(args[2]);
            }
            if (args.length == 4) {
                maxDelayMillis = Long.parseLong(args[3]);
            }
            if (failures < 0 || initialDelayMillis < 0) {
                throw new IllegalArgumentException();
            }
            policy = new RetryPolicy(maxAttempts, maxDelayMillis);
        } catch (IllegalArgumentException e) {
            err.println("Invalid comparison arguments.");
            printUsage(err);
            return 2;
        }

        out.println("RetryLab - Strategy Comparison");
        out.println("Simulated failures: " + failures);
        out.println("Maximum attempts: " + maxAttempts);
        out.println("Initial delay: " + initialDelayMillis + " ms");
        out.println("Maximum delay: " + maxDelayMillis + " ms");

        try {
            String[] names = {"None", "Fixed", "Exponential", "Exponential jitter"};
            RetryStrategy[] strategies = {
                    new FixedDelayStrategy(0),
                    new FixedDelayStrategy(initialDelayMillis),
                    new ExponentialBackoffStrategy(initialDelayMillis),
                    new ExponentialJitterStrategy(initialDelayMillis)
            };
            RetryExecutor.Result[] results = new RetryExecutor.Result[names.length];

            for (int i = 0; i < names.length; i++) {
                out.println("\n--- " + names[i] + " ---");
                RetryPolicy scenarioPolicy = i == 0
                        ? new RetryPolicy(1, maxDelayMillis)
                        : policy;
                results[i] = runScenario(executor, strategies[i], scenarioPolicy, failures);
                RetryReport.printHistory(results[i], out);
            }

            out.println("\n----- Comparison Results -----");
            out.printf("%-22s %-24s %-24s %-10s %s%n",
                    "Strategy", "Response", "Outcome", "Attempts", "Time (ms)");
            for (int i = 0; i < names.length; i++) {
                RetryExecutor.Result result = results[i];
                out.printf("%-22s %-24s %-24s %-10d %d%n",
                        names[i],
                        RetryReport.responseLabel(result.statusCode(), result.exception()),
                        result.outcome(), result.attempts(), result.elapsedMillis());
            }

            // Failed HTTP attempts are expected experimental results.
            return 0;
        } catch (IOException e) {
            err.println("Could not run comparison: " + e);
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Comparison interrupted.");
            return 1;
        }
    }

    static RetryExecutor.Result runScenario(
            RetryExecutor executor,
            RetryStrategy strategy,
            RetryPolicy policy,
            int failuresBeforeSuccess
    ) throws IOException, InterruptedException {
        RetryLabServer server = new RetryLabServer(failuresBeforeSuccess, 0);
        server.start();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + server.getPort() + "/simulate"))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            return executor.execute(request, strategy, policy);
        } finally {
            server.stop();
        }
    }

    private static void printUsage(PrintStream err) {
        err.println("Usage: RetryComparison "
                + "[failuresBeforeSuccess maxAttempts initialDelayMillis [maxDelayMillis]]");
    }
}
