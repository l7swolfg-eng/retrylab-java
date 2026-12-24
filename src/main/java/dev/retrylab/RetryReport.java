package dev.retrylab;

import java.io.PrintStream;

final class RetryReport {
    private RetryReport() {
    }

    static void printHistory(RetryExecutor.Result result, PrintStream out) {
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

    static String responseLabel(Integer status, Exception exception) {
        return status != null ? "HTTP " + status
                : exception != null ? exception.getClass().getSimpleName() : "Not sent";
    }
}
