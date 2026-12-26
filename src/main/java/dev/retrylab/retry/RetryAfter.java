package dev.retrylab.retry;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

final class RetryAfter {
    private RetryAfter() {
    }

    static long delayMillis(String value, Instant now) {
        if (value == null) {
            return 0;
        }

        String header = value.trim();
        if (header.matches("[0-9]+")) {
            // Saturate before conversion so huge valid delays still respect the cap.
            long seconds = 0;
            for (int i = 0; i < header.length(); i++) {
                int digit = header.charAt(i) - '0';
                if (seconds > (Long.MAX_VALUE - digit) / 10) {
                    return Long.MAX_VALUE;
                }
                seconds = seconds * 10 + digit;
            }
            return seconds > Long.MAX_VALUE / 1000
                    ? Long.MAX_VALUE
                    : seconds * 1000;
        }

        try {
            Instant retryAt = ZonedDateTime.parse(
                    header, DateTimeFormatter.RFC_1123_DATE_TIME
            ).toInstant();
            Duration remaining = Duration.between(now, retryAt);
            if (remaining.isNegative() || remaining.isZero()) {
                return 0;
            }

            // Round up to avoid retrying before the server's requested time.
            long millis = remaining.toMillis();
            return remaining.minusMillis(millis).isZero()
                    ? millis
                    : Math.addExact(millis, 1);
        } catch (DateTimeParseException e) {
            return 0;
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }
}
