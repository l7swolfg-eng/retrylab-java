package dev.retrylab;

import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Locale;

public class RetryLabClient {
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        return run(args, out, err, new RetryExecutor(client),
                URI.create("http://127.0.0.1:8080/simulate"));
    }

    static int run(String[] args, PrintStream out, PrintStream err,
                   RetryExecutor executor, URI uri) {
        if (args.length < 1 || args.length > 3) {
            printUsage(err);
            return 2;
        }

        String mode = args[0].toLowerCase(Locale.ROOT);
        RetryStrategy strategy = switch (mode) {
            case "none" -> new FixedDelayStrategy(0);
            case "fixed" -> new FixedDelayStrategy(1000);
            case "exponential" -> new ExponentialBackoffStrategy(1000);
            default -> null;
        };

        if (strategy == null) {
            err.println("Unknown strategy: " + args[0]);
            printUsage(err);
            return 2;
        }

        RetryPolicy policy;
        try {
            int attempts = args.length >= 2 ? Integer.parseInt(args[1]) : 3;
            long cap = args.length == 3 ? Long.parseLong(args[2])
                    : RetryPolicy.DEFAULT_MAX_DELAY_MILLIS;
            policy = new RetryPolicy(attempts, cap);
            if (mode.equals("none")) {
                policy = new RetryPolicy(1, cap);
            }
        } catch (IllegalArgumentException e) {
            err.println("Invalid maxAttempts or maxDelayMillis.");
            printUsage(err);
            return 2;
        }

        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        out.println("Retry strategy: " + mode);
        try {
            RetryExecutor.Result result = executor.execute(request, strategy, policy);

            out.println();
            RetryReport.printHistory(result, out);
            out.println("Total attempts: " + result.attempts());
            out.println("Total elapsed time: " + result.elapsedMillis() + " ms");
            out.println("Outcome: " + result.outcome());
            if (result.exception() != null) {
                err.println("Request failed: " + result.exception());
            } else {
                out.println("Final status: " + result.statusCode());
                if (result.outcome() == RetryExecutor.Outcome.SUCCESS) {
                    out.println("Success: " + result.body());
                }
            }

            return result.outcome() == RetryExecutor.Outcome.SUCCESS ? 0 : 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.println("Request interrupted.");
            return 1;
        }
    }

    private static void printUsage(PrintStream err) {
        err.println("Usage: RetryLabClient <none|fixed|exponential> "
                + "[maxAttempts [maxDelayMillis]]");
    }
}
