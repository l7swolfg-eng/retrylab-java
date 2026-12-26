# RetryLab

[![CI](https://github.com/l7swolfg-eng/retrylab-java/actions/workflows/ci.yml/badge.svg)](https://github.com/l7swolfg-eng/retrylab-java/actions/workflows/ci.yml)

**A Java 21 HTTP resilience simulator** for measuring how retries, backoff,
jitter, retry budgets, and circuit breakers affect a struggling service.

## Why

Retries can help a client survive a temporary failure, but thousands of
clients retrying together can turn a small incident into a retry storm.
RetryLab runs competing strategies against the same controlled local HTTP
server and measures both client outcomes and server load. The goal is to
understand the trade-off between successful requests, latency, and the
additional traffic that resilience mechanisms create or prevent.

## Quick start

Requires **Java 21** and **Maven 3.x**. No external services or API keys are
needed.

```bash
mvn clean package
java -jar target/retrylab.jar
```

The first experiment compares no retries, fixed delay, exponential backoff,
and full jitter for one logical request facing two simulated failures.
It prints the attempts, final outcomes and elapsed times. Optional
positional arguments are `failuresBeforeSuccess maxAttempts
initialDelayMillis [maxDelayMillis]`:

```bash
java -jar target/retrylab.jar 2 4 100 30000
```

To compare many clients competing for server capacity, run:

```bash
java -jar target/retrylab.jar simulate --scenario burst \
    --clients 200 --capacity 20 --seed 42 --runs 3 --out results/burst
```

The console shows the median metrics across independent repetitions.
Open `results/burst/timeline.svg` in a browser for an overlay of the
strategies' request timelines.

## Two scenarios

**Burst (default).** Every logical client starts together, against a server
with a fixed capacity. This experiment demonstrates synchronized retry
waves and how jitter spreads them out. The server immediately sheds
requests over its capacity instead of queuing them.

**Outage.** New logical clients arrive at a fixed rate throughout the
simulation, independently of prior completions. A configured interval
returns HTTP 503 immediately, even when capacity is available. Outside
that interval the usual capacity rule applies. A request admitted before
the outage may complete normally. This experiment tests whether budgets
and breakers limit load on an unavailable service.

Compare the same offered traffic with and without protections:

```bash
java -jar target/retrylab.jar simulate --scenario outage \
    --rate 100 --duration-ms 10000 --outage-start-ms 3000 --outage-end-ms 6000 \
    --seed 42 --runs 3 --out results/outage-unprotected

java -jar target/retrylab.jar simulate --scenario outage \
    --rate 100 --duration-ms 10000 --outage-start-ms 3000 --outage-end-ms 6000 \
    --seed 42 --runs 3 --budget 0.2 --breaker 50,20,2000 --out results/outage-protected
```

Omit either protection to isolate its effect. The default outage
configuration schedules 1,000 clients across 10 seconds, including a
three-second failure window.

## Architecture

```mermaid
flowchart TD
    ROOT["dev.retrylab<br/>RetryComparison"]
    CLI["cli<br/>SimulationCli"]
    EXP["export<br/>SimulationExport"]
    SIM["simulation<br/>LoadSimulation"]
    RET["retry<br/>RetryExecutor"]
    SRV["server<br/>RetryLabServer"]
    PRO["protection<br/>CircuitBreaker"]
    TME["time<br/>Clock"]

    ROOT -->|command arguments| CLI
    ROOT -->|run settings and strategies| SIM
    SIM -->|run metrics and medians| EXP
    CLI -->|client request and retry limits| EXP
    ROOT -->|report directory and command flags| EXP
    SIM -->|requests and policies| RET
    SIM -->|capacity and outage window| SRV
    RET -->|HTTP attempts| SRV
    SRV -->|request counts| SIM
    RET -->|originals and attempt outcomes| PRO
    PRO -->|permits and retry credits| RET
    TME -->|retry delays and timing| RET
    TME -->|arrival offsets| SIM
    TME -->|request timestamps| SRV
    TME -->|cooldown timestamps| PRO
```

Arrows show the data passed between packages, including HTTP traffic and returned results, rather than Java imports.

The client and server use Java virtual threads. A start gate synchronizes
the burst; an absolute-deadline scheduler supplies outage arrivals. Both
share a monotonic run origin. The server uses a nonblocking semaphore to
enforce capacity, synchronized 100 ms counters, and an atomic counter for
exact outage receipts. Each executor owns its attempt history; the shared
budget and breaker serialize only their state updates, never HTTP I/O or
retry sleeps. A generation-tagged breaker permit prevents completions
from an old circuit epoch from modifying a recovered breaker. Once the
client futures complete, the simulation retains an immutable snapshot of
the observed buckets and calculates metrics. Exporting uses these same
results without running the experiment again.

### Retry strategies

For a starting delay of 100 ms:

| Strategy | First three retry waits | Behavior |
|---|---|---|
| None | No retries | Baseline; fails on the first error |
| Fixed | 100, 100, 100 ms | Simple but can synchronize retry waves |
| Exponential | 100, 200, 400 ms | Reduces repeated load as failures continue |
| Full jitter | 0–100, 0–200, 0–400 ms | Randomizes each exponential wait to spread concurrent retries |

The single-request comparison includes the no-retry baseline; the
simulation supports fixed, exponential, and jitter. Use `--max-attempts 1`
to disable retries in a load experiment. Jitter uses separately seeded
random generators for each client and repetition; both exponential
strategies also have a 30-second strategy-level cap.

### Retry policy and idempotency

Only HTTP 429, 502, 503, 504 and I/O exceptions are retryable. HTTP 2xx
ends successfully; other statuses end without retries. The attempt limit
includes the original request, and interruption restores the thread's
interrupt flag and propagates.

Retries are allowed by default for GET, HEAD, PUT, DELETE, OPTIONS and
TRACE. Other methods require an `Idempotency-Key` header or an explicit
`RetryPolicy.allowNonIdempotent(true)` opt-in. A header alone does not
guarantee deduplication: the destination server must honor it.

A valid Retry-After delta-seconds or HTTP-date can increase the scheduled
wait. Malformed or past values are ignored; the policy's cap still wins:

```text
effective delay = min(maxDelay, max(strategyDelay, retryAfterDelay))
```

### Retry budget

A shared token bucket starts full (10 credits by default). Each actual
original send earns `ratio` credits, capped at capacity, and each retry
spends one credit. An exhausted budget prevents the retry and ends the
logical request. For example, a ratio of 0.2 permits roughly one retry
per five original sends in steady state, plus the initial reserve.
Breaker-blocked originals earn no credits.

Use this pattern to bound total retry amplification rather than just
lengthening the wait between retries.

### Circuit breaker

A shared count-based sliding window monitors successful calls and
retryable failures. Non-retryable responses and cancelled calls do not
enter the closed-state window.

| State | Behavior |
|---|---|
| Closed | Allow calls; open when a full window reaches the failure threshold |
| Open | Block originals and retries until the monotonic cooldown expires |
| Half-open | Admit exactly one trial; close and clear the window on success or a non-retryable response, reopen on retryable failure |

A half-open 404 closes the circuit but still fails that logical request:
the service is responding. An unused or interrupted trial releases its
slot. The executor checks the breaker before spending a retry token;
denials count once and never become actual attempts.

Use a breaker to stop repeatedly calling a service that needs time to
recover. Both guards are optional, shared across clients within a run,
and reset between repetitions and strategies.

## Simulation options

All timing flags are in milliseconds, except where explicitly noted.

| Flag | Default | Meaning |
|---|---|---|
| `--scenario` | burst | burst or outage |
| `--clients` | 200 | Simultaneous clients (burst only) |
| `--rate` | 100 | Clients per second (outage only) |
| `--duration-ms` | 10000 | Arrival duration (outage only) |
| `--outage-start-ms` | 3000 | Inclusive outage start |
| `--outage-end-ms` | 6000 | Exclusive outage end |
| `--capacity` | 20 | Maximum concurrent accepted requests |
| `--processing-ms` | 100 | Processing time of accepted requests |
| `--strategies` | fixed,exponential,jitter | Comma-separated strategy list |
| `--max-attempts` | 5 | Total attempts per logical client |
| `--initial-delay-ms` | 100 | Starting backoff delay |
| `--max-delay-ms` | 30000 | Maximum effective delay |
| `--retry-after-seconds` | absent | Optional Retry-After on 503 responses |
| `--budget` | disabled | Credits per original send, from 0 to 1 |
| `--budget-capacity` | 10 | Initial and maximum credits; requires --budget |
| `--breaker` | disabled | Failure-rate percent, window size, cooldown in ms |
| `--seed` | 42 | Base seed for deterministic jitter |
| `--runs` | 1 | Repetitions per strategy |
| `--out` | absent | Write CSV, SVG and reproducibility metadata here |

The outage window must satisfy `0 <= start < end <= duration`. The
`--clients` flag is invalid in outage mode, and timing flags specific
to outage are invalid in burst mode. Logical clients may finish after
the arrival duration.

## Results and measurement

With `--out`, RetryLab creates the destination directory and writes five
files, replacing previous files of the same names. Without it, only the
console table is printed.

| File | Contents |
|---|---|
| `summary.csv` | One row per strategy/configuration, with median metrics and resolved settings |
| `runs.csv` | One row per strategy and repetition, with raw metrics, resolved settings and run seed |
| `timeline.csv` | Original recorded received/rejected counts per strategy, run and 100 ms bucket, with bucket index and start time |
| `timeline.svg` | Self-contained median received-request timelines overlaid by strategy |
| `config.txt` | Exact original argument tokens as a POSIX-shell command, plus scenario, seed and run count |

Run numbers are one-based and the run seed is the base seed plus the
zero-based repetition index. The CSV files use unrounded numeric values;
rates are fractions (0–1), not percentages, and undefined metrics or
disabled settings have empty cells. The timeline is sparse: unrecorded
buckets have zero requests. The SVG includes those zeros when computing
each bucket's median across all runs, including runs that finished
early. In burst mode the y-axis is capped at 1.2 times the highest
median bucket after bucket zero (rounded up, minimum 1), and clipped
bucket-zero values are labeled in the legend. Outage charts include all
buckets and shade the exact outage interval.

### Metric definitions

- **Sent** counts logical HTTP attempts, including I/O exceptions.
  **Received** and **Rejected** count server-observed simulation
  requests and admission failures; transport behavior can cause the
  sent and received counts to differ.
- **Peak after bucket 0** is the largest server request count in any
  later 100 ms bucket. Bucket zero remains in the raw timeline.
- **Rejection rate** is rejected/received. **Requests per successful
  client** is all logical sends divided by successful clients, including
  the sends of clients who gave up.
- **All finished** measures time from the run start until the last
  client finishes. Success p50/p95 are nearest-rank completion
  percentiles of successful clients only, measured from their scheduled
  arrival; give-up p50 uses unsuccessful clients only.
- **Budget prevented / breaker prevented** count one denied send per
  client that stops due to that guard, not hypothetical future retries.

Outage runs additionally report:

- **Outage received** counts actual server receipts in the exact
  half-open outage interval; **outage originals** counts scheduled
  originals in that interval, including breaker-blocked clients.
- **Amplification** is outage received/outage originals. Values below
  one are possible when a breaker stops original sends.
- **Before / during / after success rates** group logical clients by
  their scheduled original arrival, irrespective of when they finish.
- **Recovery time** is the end of the first three consecutive nonempty,
  complete post-outage 100 ms arrival buckets whose combined eventual
  logical-client success rate reaches 95%, minus the outage end.
  This is a retrospective cohort measurement; N/A means no qualifying
  window before arrivals end. The number of recovered repetitions is
  reported separately.

All summary metrics are per-metric medians, not pooled client
percentiles or ratios of median totals. Undefined rates, percentiles and
recovery times are excluded from their respective across-run medians.
If all runs are undefined, the CLI prints N/A and the CSV cell is empty.

## Findings

Each value is the median of three runs with `--seed 42 --runs 3`. The
[results directory](results/) contains the raw measurements, per-run metrics,
and commands for each configuration.

| Scenario | Configuration | Successful clients | Requests per success | Outage amplification | Recovery time |
|---|---|---:|---:|---:|---:|
| Burst (200 clients, capacity 20) | Fixed | 100 / 200 | 8.00 | – | – |
| Burst | Exponential | 100 / 200 | 7.97 | – | – |
| Burst | Full jitter | 185 / 200 | 4.16 | – | – |
| Outage (100 req/s, 3 s outage) | Jitter, unprotected | 763 / 1000 | 2.88 | 4.55× | 300 ms |
| Outage | Jitter + budget 0.2 + breaker (2 s cooldown) | 582 / 1000 | 1.02 | 0.04× | 1,500 ms |
| Outage | Jitter + budget 0.2 + breaker (500 ms cooldown) | 672 / 1000 | 1.03 | 0.07× | 600 ms |

### Burst: reducing synchronized retries with jitter

Fixed delay and exponential backoff both achieved a 50% client success
rate. Although exponential backoff increases the interval between retries,
clients experiencing failures simultaneously can remain synchronized,
producing repeated spikes in server traffic. With limited server capacity,
these concentrated retry waves cause additional requests to be rejected.
Because every client retries at the same instant, each wave meets a
server that can hold only 20 requests at once, and each accepted request
occupies its slot for the full 100 ms, so the rest of the wave is rejected.
Five attempts therefore admit at most 5 × 20 = 100 clients, matching the
100 successes observed for both strategies.

Full jitter distributes retries across randomized time intervals, reducing
contention for available server capacity. In this experiment, jitter
increased the client success rate from 50% to 92.5% while reducing requests
per successful client by approximately 48% compared with fixed delay.
These results demonstrate that distributing retries over time can be more
effective than simply increasing the delay between attempts.

![Burst request timeline](results/burst/timeline.svg)

### Outage: limiting retry amplification with budgets and circuit breakers

During the sustained outage, unprotected retries generated 4.55 times as
many server requests as the number of original clients scheduled to arrive
during the failure window. Enabling a shared retry budget and circuit
breaker with a 2-second cooldown reduced this amplification to 0.04×,
substantially limiting the traffic reaching the failing server.

However, reducing server load came at the cost of client availability.
The overall client success rate decreased from 76.3% to 58.2%, while
measured recovery time increased from 300 ms to 1,500 ms. The retry
budget restricted additional attempts, while the circuit breaker
prevented requests from reaching the server during periods of sustained
failure. The breaker's cooldown could also delay the resumption of traffic
after the server became available again.

With the **500 ms cooldown**, jitter reached the recovery threshold in
**600 ms in all three [runs](results/outage-protected-500ms/runs.csv)**.
Compared with the 2-second cooldown, median client success rose from
58.2% to 67.2%, while outage amplification increased from 0.04× to 0.07×.
The shorter cooldown let the breaker check for recovery sooner, at the
cost of more requests reaching the server while it was still failing.
The [summary](results/outage-protected-500ms/summary.csv) and
[request timeline](results/outage-protected-500ms/timeline.svg) show the
results for all three strategies.

**Without retry protections**

![Unprotected outage request timeline](results/outage-unprotected/timeline.svg)

**With retry budget and circuit breaker (2 s cooldown)**

![Protected outage request timeline](results/outage-protected/timeline.svg)

### Key takeaway

Retry strategies and retry protections address different failure patterns.
Jitter reduces synchronized retry spikes by distributing requests over
time, while retry budgets and circuit breakers actively limit the volume
of traffic reaching an unhealthy service. Selecting an appropriate
configuration requires balancing client success rates, request overhead,
server load, and recovery time.

### Reproducibility and limitations

Seeded randomness makes retry delay sequences reproducible, but thread
scheduling, HTTP connection establishment, and operating system overhead
can still introduce variation between runs. Reporting medians across
multiple repetitions reduces the influence of individual outliers.
RetryLab is designed to illustrate distributed systems resilience
patterns under controlled local conditions rather than serve as a
production-scale performance benchmark.

## Programmatic use

```java
import dev.retrylab.retry.ExponentialBackoffStrategy;
import dev.retrylab.retry.RetryExecutor;
import dev.retrylab.retry.RetryPolicy;

HttpClient client = HttpClient.newHttpClient();
RetryExecutor executor = new RetryExecutor(client);
RetryExecutor.Result result = executor.execute(
        request, new ExponentialBackoffStrategy(100), new RetryPolicy(5, 30_000));
```

In this example, `request` is a Java `HttpRequest`. The result contains
the final outcome, HTTP status or exception, response body, elapsed time,
and an immutable history of attempts. Each attempt records the delay
that preceded it and the original Retry-After header, if present.
Requests blocked by the retry budget or circuit breaker do not count
as attempts because they never reach the server.

To control timing, inject a `dev.retrylab.time.Clock` and `Sleeper`
using `new RetryExecutor(client, clock, sleeper)`. This allows tests
to simulate delays without actually waiting.

To share a retry budget and circuit breaker across requests, use
`new RetryExecutor(client, clock, sleeper, budget, breaker)` with
instances of `dev.retrylab.protection.RetryBudget` and `CircuitBreaker`.
Pass `null` for either protection mechanism to disable it independently.

For custom experiments, `dev.retrylab.server.RetryLabServer` can
simulate the first N requests failing, seeded random failures, limited
server capacity, or scheduled outages. Setting the port to 0 allows
the operating system to assign an available port for testing.

## Tests and CI

```bash
mvn clean verify
mvn -Dtest=SimulationExportTest,TimelineSvgTest test
```

JUnit 5 tests cover retry policy, history, idempotency, Retry-After,
seeded jitter, budget and breaker transitions, concurrent bucket
recording, exact outage boundaries, scheduling, metrics and reports.
Unit tests use fake clocks and scripted responses rather than real
retry sleeps. Local HTTP integration tests check invariants instead of
exact timings; the outage test compares actual server traffic with and
without protection.

GitHub Actions builds and tests on pushes and pull requests with
Temurin JDK 21, then smoke-tests the packaged JAR and its five export
files.

## License

MIT — see [LICENSE](LICENSE).
