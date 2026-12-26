package dev.retrylab.server;

import java.util.Objects;

/** Immutable configuration; a fresh admission controller is created on each start. */
public sealed interface ServerMode permits ServerMode.FirstRequests,
        ServerMode.RandomFailures, ServerMode.Capacity, ServerMode.Outage {

    /**
     * Rejects a fixed prefix of requests and accepts the remainder.
     * @param failures initial requests to reject
     */
    record FirstRequests(int failures) implements ServerMode {
        /**
         * Rejects the given number of initial requests.
         * @param failures initial requests to reject
         * @throws IllegalArgumentException if the number of failures is negative
         */
        public FirstRequests {
            if (failures < 0) {
                throw new IllegalArgumentException("Failures cannot be negative");
            }
        }
    }

    /**
     * Uses a seeded probability to decide whether each new request fails.
     * @param failureRate probability of rejecting an arrival
     * @param seed seed for reproducible failure decisions
     */
    record RandomFailures(double failureRate, long seed) implements ServerMode {
        /**
         * Validates the failure probability for a seeded sequence.
         * @param failureRate failure probability between zero and one
         * @param seed random seed
         * @throws IllegalArgumentException if the probability is not finite or lies outside zero to one
         */
        public RandomFailures {
            if (!Double.isFinite(failureRate) || failureRate < 0 || failureRate > 1) {
                throw new IllegalArgumentException("Failure rate must be between 0 and 1");
            }
        }
    }

    /**
     * Rejects excess work immediately instead of queuing it behind active requests.
     * @param maxInFlight simultaneous processing slots
     * @param processingMillis accepted request duration in milliseconds
     * @param retryAfterSeconds optional rejection hint in seconds
     */
    record Capacity(int maxInFlight, long processingMillis, Long retryAfterSeconds)
            implements ServerMode {
        /**
         * Uses 100 ms of processing time and sends no retry hint.
         * @param maxInFlight maximum concurrent admitted requests
         * @throws IllegalArgumentException if capacity is not positive or a supplied duration is negative
         */
        public Capacity(int maxInFlight) {
            this(maxInFlight, 100, null);
        }

        /**
         * Defines admission limits, processing time and optional retry hints.
         * @param maxInFlight maximum concurrent admitted requests
         * @param processingMillis work time per admitted request in milliseconds
         * @param retryAfterSeconds optional delay on rejection, in seconds
         * @throws IllegalArgumentException if capacity is not positive or a supplied duration is negative
         */
        public Capacity {
            if (maxInFlight < 1) {
                throw new IllegalArgumentException("Capacity must be at least 1");
            }
            if (processingMillis < 0) {
                throw new IllegalArgumentException("Processing time cannot be negative");
            }
            if (retryAfterSeconds != null && retryAfterSeconds < 0) {
                throw new IllegalArgumentException("Retry-After cannot be negative");
            }
        }
    }

    /**
     * Applies a complete service outage on top of the usual capacity limit.
     * @param capacity normal admission settings
     * @param window half-open failure interval
     */
    record Outage(Capacity capacity, OutageWindow window) implements ServerMode {
        /**
         * Combines capacity admission with a mandatory rejection interval.
         * @param capacity normal admission limits outside the outage
         * @param window half-open outage interval
         */
        public Outage {
            Objects.requireNonNull(capacity);
            Objects.requireNonNull(window);
        }
    }

    /**
     * Finds the processing limits shared by capacity and outage modes.
     * @return the capacity settings, or null in failure-only modes
     */
    default Capacity capacitySettings() {
        return switch (this) {
            case Capacity capacity -> capacity;
            case Outage outage -> outage.capacity();
            default -> null;
        };
    }

    /**
     * Selects the seeded, capacity or first-failures mode for the standalone server.
     * @param args command-line arguments in their original order
     * @return validated admission settings
     * @throws IllegalArgumentException if a mode or one of its arguments is invalid
     */
    static ServerMode parse(String[] args) {
        if (args.length == 0) {
            return new FirstRequests(2);
        }
        return switch (args[0]) {
            case "random" -> {
                if (args.length != 3) {
                    throw new IllegalArgumentException("Expected random rate seed");
                }
                yield new RandomFailures(Double.parseDouble(args[1]), Long.parseLong(args[2]));
            }
            case "capacity" -> {
                if (args.length < 2 || args.length > 4) {
                    throw new IllegalArgumentException("Expected capacity limit [processingMillis [retryAfterSeconds]]");
                }
                yield new Capacity(Integer.parseInt(args[1]),
                        args.length >= 3 ? Long.parseLong(args[2]) : 100,
                        args.length == 4 ? Long.valueOf(args[3]) : null);
            }
            default -> {
                if (args.length != 1) {
                    throw new IllegalArgumentException("Expected number of initial failures");
                }
                yield new FirstRequests(Integer.parseInt(args[0]));
            }
        };
    }
}
