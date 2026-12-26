package dev.retrylab.retry;

import java.io.PrintStream;

/** Formats attempt histories, response labels and single-client outcomes without sending requests. */
public final class RetryReport {
    private RetryReport() {
    }

    /**
     * Prints each actual send with its preceding delay and original Retry-After value.
     * @param result completed logical request
     * @param out normal output stream
     */
    public static void printHistory(RetryExecutor.Result result, PrintStream out) {
        out.printf("%-10s %-24s %-18s %s%n",
                "Attempt", "Response", "Delay before", "Retry-After");

        for (RetryExecutor.Attempt attempt : result.history()) {
            out.printf("%-10d %-24s %-18s %s%n",
                    attempt.number(),
                    responseLabel(attempt.statusCode(), attempt.exception()),
                    attempt.delayBeforeMillis() + " ms",
                    attempt.retryAfter() == null ? "-" : attempt.retryAfter());
        }
    }

    /**
     * Selects a concise label for a comparison table cell.
     * @param status HTTP code, or null if no response arrived
     * @param exception transport failure, or null if absent
     * @return the HTTP status, exception type or an indication that nothing was sent
     */
    public static String responseLabel(Integer status, Exception exception) {
        return status != null ? "HTTP " + status
                : exception != null ? exception.getClass().getSimpleName() : "Not sent";
    }

    /**
     * Prints the attempt table and terminal client outcome, directing transport errors to diagnostics.
     * @param result completed logical request
     * @param out normal output stream
     * @param err diagnostic stream
     */
    public static void printClient(RetryExecutor.Result result, PrintStream out, PrintStream err) {
        out.println();
        printHistory(result, out);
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
    }
}
