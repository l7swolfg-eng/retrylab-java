package dev.retrylab;

import java.util.Objects;

/** Immutable configuration; a fresh admission controller is created on each start. */
public sealed interface ServerMode permits ServerMode.FirstRequests,
        ServerMode.RandomFailures, ServerMode.Capacity, ServerMode.Outage {

    record FirstRequests(int failures) implements ServerMode {
        public FirstRequests {
            if (failures < 0) {
                throw new IllegalArgumentException("Failures cannot be negative");
            }
        }
    }

    record RandomFailures(double failureRate, long seed) implements ServerMode {
        public RandomFailures {
            if (!Double.isFinite(failureRate) || failureRate < 0 || failureRate > 1) {
                throw new IllegalArgumentException("Failure rate must be between 0 and 1");
            }
        }
    }

    record Capacity(int maxInFlight, long processingMillis, Long retryAfterSeconds)
            implements ServerMode {
        public Capacity(int maxInFlight) {
            this(maxInFlight, 100, null);
        }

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

    record Outage(Capacity capacity, OutageWindow window) implements ServerMode {
        public Outage {
            Objects.requireNonNull(capacity);
            Objects.requireNonNull(window);
        }
    }

    default Capacity capacitySettings() {
        return switch (this) {
            case Capacity capacity -> capacity;
            case Outage outage -> outage.capacity();
            default -> null;
        };
    }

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
