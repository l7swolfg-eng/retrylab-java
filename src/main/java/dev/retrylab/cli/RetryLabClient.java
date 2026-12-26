package dev.retrylab.cli;

import dev.retrylab.export.SimulationExport;

import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.function.ToIntFunction;

/** Parses the standalone client command and assigns its process exit status. */
public final class RetryLabClient {
    private RetryLabClient() {
    }

    /**
     * Executes the standalone client and exits with its status.
     * @param args command-line arguments in their original order
     */
    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /**
     * Processes a command without terminating the JVM.
     * @param args command-line arguments in their original order
     * @param out normal output stream
     * @param err diagnostic stream
     * @return zero on success, one on execution failure or two for invalid usage
     */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        return run(args, out, err, command -> SimulationExport.printClient(
                command.request(), command.mode(), command.attempts(), command.maxDelayMillis(), out, err),
                URI.create("http://127.0.0.1:8080/simulate"));
    }

    /**
     * Describes the validated request, strategy and retry limits for one client.
     * @param request GET request for the selected endpoint
     * @param mode normalized strategy name
     * @param attempts limit including the original
     * @param maxDelayMillis optional per-retry ceiling in milliseconds
     */
    public record Command(HttpRequest request, String mode, int attempts, OptionalLong maxDelayMillis) {
    }

    /**
     * Routes a validated command to the supplied request reporter.
     * @param args command-line arguments in their original order
     * @param out normal output stream
     * @param err diagnostic stream
     * @param report executes the parsed command and returns its exit code
     * @param uri destination of the simulated GET
     * @return zero on success, one on failure or two for invalid usage
     */
    public static int run(String[] args, PrintStream out, PrintStream err,
                          ToIntFunction<Command> report, URI uri) {
        try {
            Command command = parse(args, uri, err);
            if (command == null) {
                printUsage(err);
                return 2;
            }
            return report.applyAsInt(command);
        } catch (RuntimeException e) {
            err.println("Request failed: " + e);
            return 1;
        }
    }

    private static Command parse(String[] args, URI uri, PrintStream err) {
        if (args.length < 1 || args.length > 3) {
            return null;
        }
        String mode = args[0].toLowerCase(Locale.ROOT);
        if (!mode.equals("none") && !mode.equals("fixed") && !mode.equals("exponential")) {
            err.println("Unknown strategy: " + args[0]);
            return null;
        }

        try {
            int attempts = args.length >= 2 ? Integer.parseInt(args[1]) : 3;
            OptionalLong cap = args.length == 3 ? OptionalLong.of(Long.parseLong(args[2]))
                    : OptionalLong.empty();
            if (attempts < 1 || cap.orElse(0) < 0) {
                throw new IllegalArgumentException();
            }
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).GET().build();
            return new Command(request, mode, mode.equals("none") ? 1 : attempts, cap);
        } catch (IllegalArgumentException e) {
            err.println("Invalid maxAttempts or maxDelayMillis.");
            return null;
        }
    }

    private static void printUsage(PrintStream err) {
        err.println("Usage: RetryLabClient <none|fixed|exponential> "
                + "[maxAttempts [maxDelayMillis]]");
    }
}
