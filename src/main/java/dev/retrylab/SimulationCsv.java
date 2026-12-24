package dev.retrylab;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/** CSV columns use unrounded numbers and empty cells for undefined values. */
final class SimulationCsv {
    private static final String CONFIG_HEADER =
            "scenario,strategy,seed,runs,clients,capacity,processing_ms,max_attempts,"
            + "initial_delay_ms,max_delay_ms,retry_after_seconds,budget_ratio,budget_capacity,"
            + "breaker_failure_rate_percent,breaker_window,breaker_cooldown_ms,"
            + "rate_per_second,duration_ms,outage_start_ms,outage_end_ms";
    private static final String METRIC_HEADER =
            "requests_sent,requests_received,requests_rejected,peak_after_bucket_0,"
            + "rejection_rate,requests_per_successful_client,all_finished_ms,successful_clients,"
            + "clients_gave_up,budget_prevented,breaker_prevented,success_p50_ms,success_p95_ms,"
            + "give_up_p50_ms,outage_received,outage_originals,outage_amplification,"
            + "before_success_rate,during_success_rate,after_success_rate,recovery_ms";
    private static final String TIMELINE_HEADER =
            "scenario,strategy,run,run_seed,bucket_index,bucket_start_ms,received,rejected";

    private SimulationCsv() {
    }

    static String summary(LoadSimulation.Config config, List<LoadSimulation.StrategySummary> results) {
        StringBuilder csv = new StringBuilder(CONFIG_HEADER + "," + METRIC_HEADER + ",recovered_runs\n");
        for (var result : results) {
            List<String> fields = configFields(config, result.strategy());
            SimulationSummary m = result.median();
            add(fields, m.totalRequestsSent(), m.requestsReceived(), m.requestsRejected(),
                    m.peakRequestsAfterBucketZero(), m.rejectionRate(), m.requestsPerSuccessfulClient(),
                    m.allClientsFinishedMillis(), m.successfulClients(), m.clientsGaveUp(),
                    m.budgetPrevented(), m.breakerPrevented(), m.successP50Millis(), m.successP95Millis(),
                    m.giveUpP50Millis());
            if (m.outage().isPresent()) {
                var o = m.outage().orElseThrow();
                add(fields, o.requestsReceivedDuringOutage(), o.originalArrivalsDuringOutage(),
                        o.retryAmplification(), o.beforeSuccessRate(), o.duringSuccessRate(),
                        o.afterSuccessRate(), o.recoveryMillis(), o.recoveredRuns());
            } else {
                blanks(fields, 8);
            }
            row(csv, fields);
        }
        return csv.toString();
    }

    static String runs(LoadSimulation.Config config, List<LoadSimulation.StrategySummary> results) {
        StringBuilder csv = new StringBuilder(CONFIG_HEADER + ",run,run_seed," + METRIC_HEADER + "\n");
        for (var result : results) {
            for (int i = 0; i < result.runs().size(); i++) {
                List<String> fields = configFields(config, result.strategy());
                add(fields, i + 1, config.seed() + i);
                SimulationMetrics m = result.runs().get(i);
                add(fields, m.totalRequestsSent(), m.requestsReceived(), m.requestsRejected(),
                        m.peakRequestsAfterBucketZero(), m.rejectionRate(), m.requestsPerSuccessfulClient(),
                        m.allClientsFinishedMillis(), m.successfulClients(), m.clientsGaveUp(),
                        m.budgetPrevented(), m.breakerPrevented(), m.successP50Millis(), m.successP95Millis(),
                        m.giveUpP50Millis());
                if (m.outage().isPresent()) {
                    var o = m.outage().orElseThrow();
                    add(fields, o.requestsReceivedDuringOutage(), o.originalArrivalsDuringOutage(),
                            o.retryAmplification(), o.beforeSuccessRate(), o.duringSuccessRate(),
                            o.afterSuccessRate(), o.recoveryMillis());
                } else {
                    blanks(fields, 7);
                }
                row(csv, fields);
            }
        }
        return csv.toString();
    }

    static String timeline(LoadSimulation.Config config, List<LoadSimulation.StrategySummary> results) {
        StringBuilder csv = new StringBuilder(TIMELINE_HEADER + "\n");
        for (var result : results) {
            for (int i = 0; i < result.runs().size(); i++) {
                for (var bucket : result.runs().get(i).buckets()) {
                    List<String> fields = new ArrayList<>();
                    add(fields, scenario(config), name(result.strategy()), i + 1, config.seed() + i,
                            bucket.index(), bucket.index() * RequestBuckets.BUCKET_MILLIS,
                            bucket.received(), bucket.rejected());
                    row(csv, fields);
                }
            }
        }
        return csv.toString();
    }

    static String scenario(LoadSimulation.Config config) {
        return config.outage() == null ? "burst" : "outage";
    }

    static String name(LoadSimulation.Strategy strategy) {
        return strategy.name().toLowerCase(Locale.ROOT);
    }

    private static List<String> configFields(LoadSimulation.Config c, LoadSimulation.Strategy strategy) {
        List<String> fields = new ArrayList<>();
        add(fields, scenario(c), name(strategy), c.seed(), c.runs(), c.clients(),
                c.serverMode().maxInFlight(), c.serverMode().processingMillis(),
                c.policy().maxAttempts(), c.initialDelayMillis(), c.policy().maxDelayMillis(),
                c.serverMode().retryAfterSeconds());
        if (c.budget() == null) {
            blanks(fields, 2);
        } else {
            add(fields, c.budget().ratio(), c.budget().capacity());
        }
        if (c.breaker() == null) {
            blanks(fields, 3);
        } else {
            add(fields, c.breaker().failureRatePercent(), c.breaker().windowSize(), c.breaker().cooldownMillis());
        }
        if (c.outage() == null) {
            blanks(fields, 4);
        } else {
            add(fields, c.outage().schedule().ratePerSecond(), c.outage().schedule().durationMillis(),
                    c.outage().window().startMillis(), c.outage().window().endMillis());
        }
        return fields;
    }

    private static void add(List<String> fields, Object... values) {
        for (Object value : values) {
            fields.add(switch (value) {
                case null -> "";
                case OptionalDouble d -> d.isPresent() ? Double.toString(d.getAsDouble()) : "";
                case OptionalLong l -> l.isPresent() ? Long.toString(l.getAsLong()) : "";
                default -> value.toString();
            });
        }
    }

    private static void blanks(List<String> fields, int count) {
        for (int i = 0; i < count; i++) {
            fields.add("");
        }
    }

    private static void row(StringBuilder csv, List<String> fields) {
        // All fields are numbers, fixed enum names, or empty: no CSV quoting is needed.
        csv.append(String.join(",", fields)).append('\n');
    }
}
