# RetryLab

A Java-based HTTP retry simulator for exploring and comparing retry strategies
under controlled failure conditions.

RetryLab starts a local server that simulates temporary failures, then measures
how different retry strategies respond. It supports no retries, fixed delays,
exponential backoff, and exponential backoff with full jitter. It can also
simulate a concurrent burst of clients competing for limited server capacity,
or sustained open-loop traffic through a temporary outage.

## Requirements

- Java 21
- Maven 3.x

Build and run the JUnit 5 tests:

```bash
mvn clean test
```

## Usage

### 1. Start the simulated server

```bash
java -cp target/classes dev.retrylab.RetryLabServer 2
```

The server listens on `127.0.0.1:8080`. The argument sets the number of initial
failures on `/simulate`; subsequent requests return HTTP 200.

- `GET /health` returns HTTP 200 without changing the failure counter.
- `GET /simulate` returns HTTP 503 until the configured number of failures
  has been reached.
- Non-GET requests to `/simulate` return HTTP 405.

Stop the server with Ctrl+C. Restart it between manual comparison experiments
to reset the failure counter.

The server also supports seeded random failures and capacity-limited
processing. Each mode returns HTTP 503 for rejected simulated requests:

```bash
# Reject each request with probability 0.25, using seed 42.
java -cp target/classes dev.retrylab.RetryLabServer random 0.25 42

# Admit up to 20 simultaneous requests; hold a permit for 100 ms of processing.
java -cp target/classes dev.retrylab.RetryLabServer capacity 20 100

# Include Retry-After: 1 on capacity rejections.
java -cp target/classes dev.retrylab.RetryLabServer capacity 20 100 1
```

The capacity arguments are `limit [processingMillis [retryAfterSeconds]]`.
Processing defaults to 100 ms. Rejected requests shed load immediately,
without processing or waiting for a permit. The optional Retry-After is
expressed in delta-seconds and is sent only with capacity or outage rejections.

Programmatic callers can construct a `RetryLabServer` with
`ServerMode.FirstRequests`, `ServerMode.RandomFailures`, or
`ServerMode.Capacity`, or `ServerMode.Outage` (capacity plus an outage window),
with a port (0 assigns a free port). Starting or restarting a standalone server
resets its admission state and time buckets.

### 2. Run the client

In another terminal:

```bash
java -cp target/classes dev.retrylab.RetryLabClient none
java -cp target/classes dev.retrylab.RetryLabClient fixed
java -cp target/classes dev.retrylab.RetryLabClient exponential
```

The fixed and exponential clients use an initial delay of 1,000 ms, three
maximum attempts, and a 30,000 ms maximum delay by default. The no-retry mode
always allows exactly one attempt.

Optional arguments let you configure the attempt limit and delay cap:

```bash
java -cp target/classes dev.retrylab.RetryLabClient fixed 4 500
```

Arguments: strategy, optional `maxAttempts`, optional `maxDelayMillis`.
That example allows four total attempts (three retries) with waits capped
at 500 ms.

The client prints attempt history and the final outcome. Exit codes:

- `0`: successful HTTP response (2xx)
- `1`: retries exhausted, non-retryable failure, or interruption
- `2`: invalid command-line arguments

### 3. Compare all strategies

```bash
java -cp target/classes dev.retrylab.RetryComparison
```

Default configuration:

- Two simulated failures before success
- Three maximum attempts
- 1,000 ms initial delay
- 30,000 ms maximum delay

Customize the experiment:

```bash
java -cp target/classes dev.retrylab.RetryComparison 3 4 500 2000
```

Arguments: `failuresBeforeSuccess maxAttempts initialDelayMillis [maxDelayMillis]`.
The fourth argument is optional and defaults to 30,000 ms.

Each strategy runs against a fresh server on an automatically allocated port.
The comparison prints the attempt history and a final table with response,
outcome, attempt count, and elapsed time. No separate server is required.

The comparison exits with code 0 when the experiment completes, even if one
or more strategies fail to obtain a successful HTTP response. A server startup
error or interruption returns 1; invalid arguments return 2.

### 4. Simulate many clients against limited capacity

```bash
java -cp target/classes dev.retrylab.RetryComparison simulate \
    --clients 200 --capacity 20 --strategies fixed,exponential,jitter \
    --seed 42 --runs 3
```

A fresh local server and HTTP client are created for every strategy and
repetition. Each simulated client uses its own retry strategy and a shared
thread-safe HTTP client configured explicitly for HTTP/1.1 because the
JDK server does not support HTTP/2.

- **Burst (default):** a start gate releases all client virtual threads
  together once they are ready. Capacity mode reveals how simultaneous
  retries can amplify overload and how jitter spreads them out.
- **Outage:** clients arrive at a fixed rate independently of previous
  completions. During the configured half-open time interval, every
  simulated GET returns 503 immediately; otherwise, capacity admission
  and processing work normally. Requests accepted before the outage may
  finish normally. This scenario reveals how budgets and breakers reduce
  load during sustained failures rather than just redistribute retries.

Both scenarios share a monotonic start timestamp between the arrival
scheduler and the server. Outage arrivals use absolute deadlines, not
a delay relative to the previous client; slow responses do not slow the
offered traffic.

| Flag | Default | Meaning |
|------|---------|---------|
| `--scenario` | burst | burst or outage |
| `--clients` | 200 | Number of simultaneous clients; burst only |
| `--rate` | 100 | Original clients per second; outage only |
| `--duration-ms` | 10000 | Duration of scheduled arrivals; outage only |
| `--outage-start-ms` | 3000 | Inclusive outage start; outage only |
| `--outage-end-ms` | 6000 | Exclusive outage end; outage only |
| `--capacity` | 20 | Maximum accepted requests in flight |
| `--strategies` | fixed,exponential,jitter | Comma-separated strategies to compare |
| `--seed` | 42 | Base seed for client retry randomness |
| `--runs` | 1 | Independent repetitions per strategy |
| `--max-attempts` | 5 | Total attempts per client, including the first |
| `--initial-delay-ms` | 100 | Starting strategy delay in milliseconds |
| `--max-delay-ms` | 30000 | Maximum effective retry delay in milliseconds |
| `--processing-ms` | 100 | Processing time per accepted request |
| `--retry-after-seconds` | absent | Optional server-requested wait on HTTP 503 |
| `--budget` | disabled | Retry credits earned per original send, between 0 and 1 |
| `--budget-capacity` | 10 | Maximum and initial retry credits; requires --budget |
| `--breaker` | disabled | Failure rate percent, window size, cooldown in ms |

Enable either protection independently or use both:

```bash
java -cp target/classes dev.retrylab.RetryComparison simulate \
    --clients 200 --capacity 20 --seed 42 --runs 3 \
    --budget 0.2 --budget-capacity 10 --breaker 50,20,2000
```

The breaker arguments are `failureRatePercent,window,cooldownMs`.
When enabled, the usual configuration is 50% of the last 20 eligible
completed calls and a 2,000 ms cooldown. Each run and strategy gets a fresh
budget and breaker, shared across that run's clients.

To compare strategies during a sustained outage with the default traffic
schedule:

```bash
java -cp target/classes dev.retrylab.RetryComparison simulate --scenario outage
```

To evaluate both protections under the same offered load:

```bash
java -cp target/classes dev.retrylab.RetryComparison simulate --scenario outage \
    --rate 100 --duration-ms 10000 --outage-start-ms 3000 --outage-end-ms 6000 \
    --capacity 20 --budget 0.2 --breaker 50,20,2000 --runs 3
```

Compare the guarded run against the same configuration without the budget
and breaker (or enable either separately). The defaults schedule 1,000
original clients and a three-second outage. The window must satisfy
`0 <= start < end <= duration`; `--clients` is invalid in outage mode, and
outage-specific flags are invalid in burst mode. Logical requests may finish
after the arrival duration.

For a quicker smoke test:

```bash
java -cp target/classes dev.retrylab.RetryComparison simulate \
    --clients 20 --capacity 5 --runs 2 --processing-ms 10 \
    --initial-delay-ms 10 --max-delay-ms 100
```

Each row of the comparison table reports the median of each metric across
runs (for an even number of runs, the two middle values are averaged).
Metrics are calculated separately for each run:

- **Sent:** sum of client attempts, including those ending in IOException.
  This counts logical sends by RetryExecutor, not underlying TCP packets
  or internal HTTP-client retransmissions.
- **Received / Rejected:** server-observed GET requests to /simulate and
  those denied admission (HTTP 503). Health checks and invalid methods
  are excluded. Transport errors or internal retries can make these
  counters differ from the logical client attempt count.
- **Peak b1+/100ms:** maximum received requests in any 100 ms bucket
  after bucket 0, or zero if there are no later buckets. Excluding the first
  bucket reduces the influence of the initial arrival burst and early
  retries on the peak comparison. Simulation buckets are relative to the
  common run start, so connection setup or slow scheduling may spread initial arrivals
  into later buckets; this metric is not a count of retries only.
- **Reject %:** rejected / received, expressed as a percentage. All buckets
  (including bucket 0) contribute to the numerator and denominator.
- **Req/success:** total logical sends / successful clients, including all
  attempts by clients who eventually gave up. This measures total client
  request effort per successful completion, not the average attempts of
  successful clients alone.
- **All(ms):** elapsed time from the common run start until the last
  client completes, whether successful or not.
- **Success / Gave up:** number of clients completing successfully and
  number that finish without a successful response.
- **Budget blocks / Breaker blocks:** send attempts prevented by each
  protection, including breaker-denied initial requests. A denial stops
  the client and counts once. These are not actual sends, not server
  rejections, and not hypothetical future retries. Guarded runs can send
  fewer requests than the number of clients if original requests are blocked.
- **p50(ms) / p95(ms):** nearest-rank completion time percentiles of
  successful clients only, measured from each scheduled original arrival.
- **Give-up p50:** nearest-rank median time to give up, calculated
  separately over unsuccessful clients.

The bucket timeline retains its received/rejected counts and 100 ms
resolution, including bucket 0; only the reported peak excludes it. Each ratio
is computed per run before taking the median, rather than dividing the
median counts. A ratio is undefined when its denominator is zero, and a
percentile is undefined if no clients qualify in that run. Undefined
values are omitted from the respective across-run medians, and the table
prints N/A if no run has a defined value. The separate success and give-up
counts prevent a strategy from looking fast simply because it abandons
clients quickly.

Outage mode adds a second table:

- **Outage recv:** actual server receipts in the outage window, with an
  inclusive start and exclusive end. It is counted at handler arrival,
  not estimated from the 100 ms timeline.
- **Outage orig:** scheduled original arrivals in the outage window,
  including clients whose original request was blocked by the breaker.
- **Amplification:** Outage recv divided by Outage orig. It includes retries
  from clients that arrived earlier and can be below one when protection
  prevents original sends.
- **Before % / During % / After %:** eventual logical-client success rate
  grouped by scheduled original arrival, regardless of when each client
  finishes. A blocked or exhausted client is unsuccessful.
- **Recovery(ms):** time from the outage's end to the end of the first
  three consecutive nonempty 100 ms arrival buckets whose combined
  eventual logical-client success rate reaches at least 95%. Only complete
  buckets wholly after the outage and within the arrival duration qualify;
  straddling or partial buckets do not. This is a retrospective cohort
  measure, not the time when the server reports its recovery. N/A means
  no qualifying window occurred. Across repetitions the recovery median
  uses defined values only; **Recovered** reports how many runs qualified.

The seed is used to derive a separate random generator for every client
and repetition, in client-index order, and the same seed schedule is
used for each strategy. Random failure mode also resets its seeded
generator on server restart. Thread scheduling, HTTP connection setup,
OS scheduling, and network overhead can still change real timings and
admission order. Repeating runs and reporting medians reduces some of
that variation but does not make results deterministic.

## Retry policy

`RetryPolicy` defines retryability, the attempt budget, and the maximum
delay between requests. An attempt counts whether it returns an HTTP
response or encounters an I/O exception.

| Response or failure | Behavior |
|---------------------|----------|
| HTTP 2xx | Success; stop |
| HTTP 429, 502, 503, 504 | Retry if the request is eligible and attempts remain |
| IOException (including connection errors) | Retry if the request is eligible and attempts remain |
| Other HTTP statuses | Non-retryable failure; stop |
| InterruptedException | Restore the thread's interrupt flag and propagate |

`maxAttempts` includes the initial request. It must be at least 1, and
`maxDelayMillis` must be non-negative. An eligible failure on the final
attempt produces the exhausted outcome; there is no subsequent sleep.

### Request idempotency

By default, retries are allowed only for GET, HEAD, PUT, DELETE, OPTIONS,
and TRACE. Repeating a non-idempotent request such as POST or PATCH could
duplicate a side effect when the server processed the original request
but its response was lost or failed.

Other methods are eligible for retry only if the request includes an
`Idempotency-Key` header or the policy explicitly opts in:

```java
RetryPolicy policy = new RetryPolicy(3, 30_000).allowNonIdempotent(true);
```

Without either opt-in, a normally retryable status or IOException produces
`NON_RETRYABLE_FAILURE` immediately. The opt-in does not change retryable
statuses, attempt limits, or delay caps. The header is a caller opt-in:
RetryLab does not validate its value or implement server-side deduplication.
Use a meaningful key and a server that honors it, or only explicitly opt
in when resending the request is safe.

### Retry-After

A retryable HTTP response may provide a `Retry-After` header. RetryLab
accepts non-negative delta-seconds (for example, `Retry-After: 3`) and
HTTP-date values in RFC 1123 format (for example,
`Retry-After: Thu, 01 Jan 2026 00:00:05 GMT`).

The effective delay is:

```text
min(maxDelayMillis, max(strategyDelay, retryAfterDelay))
```

The HTTP date is evaluated against the injected wall clock after the
response arrives. Malformed or past values are ignored for scheduling, but
the raw header is retained in the history. The configured delay cap takes
precedence even if the server requests a longer wait.

## Retry budget and circuit breaker

These optional protections compose with the existing attempt policy,
backoff strategies, and Retry-After handling. Both are disabled by default.

### Retry budget

A retry budget limits retry amplification when many clients experience a
failure at once. It is a shared token bucket that starts full at the
configured capacity (10 tokens by default).

- Every admitted original request deposits `ratio` tokens, capped at the
  bucket capacity, regardless of whether that request succeeds or fails.
- Every admitted retry spends one token; retry responses do not refill it.
- If a retry cannot spend a token, execution stops with
  `RETRY_BUDGET_EXHAUSTED` and does not send the retry.

For example, `--budget 0.2` permits roughly one retry for every five original
requests in steady state, plus the initial reserve. Over a run, retries
cannot exceed the initial capacity plus ratio times the original sends;
credits discarded when the bucket is full can make the actual limit lower.
An original request prevented by the breaker does not earn credit. Use a
retry budget when limiting overall retry traffic is important, regardless
of the outcome of original requests.

### Circuit breaker

A circuit breaker temporarily stops requests to a service experiencing
many failures so that it has a chance to recover.

- **Closed:** requests are admitted. The breaker keeps a sliding window of
  the last N eligible completed calls (successes and retryable HTTP
  statuses 429, 502, 503, 504 or IOException failures). Non-retryable
  responses and interrupted/cancelled calls do not enter this window.
  Once N calls are present, a failure rate at or above the configured
  threshold opens the breaker.
- **Open:** new original requests and retries are blocked with
  `CIRCUIT_OPEN` until the monotonic cooldown expires. Already admitted
  calls are not cancelled.
- **Half-open:** exactly one trial call can be in flight. All other calls
  are blocked. A successful trial or non-retryable response (such as 404)
  closes the breaker and clears its failure window; a retryable failure
  reopens it and restarts the cooldown. A non-retryable response still
  fails the logical request. Cancelling an unused or interrupted
  trial releases the slot for another trial without recording a failure.

The default programmatic configuration is a 50% failure threshold over
20 completed calls and a 2-second cooldown. Use a circuit breaker when
continued failures suggest that a downstream service needs recovery time.
Retryable failure classification measures the service response independently
of whether a specific request method is eligible to retry.

### Composing the protections

Before each actual send, the executor checks the circuit breaker, then
deposits original-request credit or spends a retry token. A breaker denial
never spends credit; if the budget denies a half-open retry, its unused
trial permit is released. Retry backoff is performed before these admission
checks so that a planned retry can become eligible during the wait, but
that delay can also precede a blocked send. Neither protection bypasses
the existing retry policy or idempotency rules. Each denied request counts
once and is absent from the attempt history.

Programmatic use:

```java
Clock clock = Clock.system();
RetryBudget budget = new RetryBudget(0.2, 10);
CircuitBreaker breaker = new CircuitBreaker(
        new CircuitBreaker.Config(50, 20, 2000), clock);
RetryExecutor executor = new RetryExecutor(
        client, clock, Sleeper.system(), budget, breaker);
```

Pass null for either optional protection to disable it. Reuse the same
instances across executors or clients targeting the same simulated service
to share the limit and breaker state.

## Retry strategies

The strategy calculates the wait before retry number 1, 2, and so on.
The policy then applies the `Retry-After` rule and configured cap.

| Strategy | Waits with a 1,000 ms starting delay |
|----------|-------------------------------------|
| None | No retries (maxAttempts = 1) |
| Fixed delay | 1,000; 1,000; 1,000 ms |
| Exponential backoff | 1,000; 2,000; 4,000 ms |
| Exponential backoff with full jitter | 0–1,000; 0–2,000; 0–4,000 ms |

Both exponential strategies retain their 30,000 ms strategy-level cap.
The policy also applies the configurable cap to the final wait, including
any wait requested by the server.

Jitter distributes simultaneous retry requests over time. It accepts an
injected Java `RandomGenerator`, so supplying `new Random(seed)` makes
the generated delays reproducible.

## Project architecture

- **RetryLabServer** — a startable and stoppable HTTP failure simulator.
  Construct with a port of 0 to let the OS allocate a free port and retrieve
  the actual port with `getPort()`.
- **ServerMode / RequestAdmission** — immutable failure-mode configuration
  and per-server admission state.
- **RequestBuckets** — thread-safe, arrival-time request and rejection counters.
- **LoadSimulation** — launches virtual-thread clients in burst or
  open-loop mode and runs independent trials for each strategy.
- **RunTimeline / ArrivalSchedule** — shared monotonic origin and absolute
  arrival deadlines.
- **OutageWindow / OutageScenario** — validated outage interval and offered
  traffic schedule.
- **OutageMetrics** — exact outage load, amplification, arrival-cohort
  success and recovery measurements.
- **SimulationMetrics / SimulationSummary** — per-run measurements and
  per-metric medians across repetitions.
- **SimulationCli** — parses the simulate subcommand and formats the table.
- **RetryLabClient** — command-line entry point for individual strategies.
- **RetryComparison** — runs independent scenarios using RetryLabServer.
- **RetryExecutor** — sends requests, applies the policy and strategy,
  and returns results without printing.
- **RetryPolicy** — defines retryability, max attempts, and delay cap.
- **RetryAfter** — parses server-requested retry delays.
- **RetryBudget** — synchronized traffic-funded retry token bucket.
- **CircuitBreaker** — synchronized sliding failure window, cooldown, and
  atomic half-open trial admission.
- **RetryStrategy** — interface implemented by the fixed, exponential,
  and jitter strategies.
- **Clock / Sleeper** — injectable wall and monotonic clock and wait
  abstractions. Live execution uses system time and Thread.sleep.
- **RetryReport** — formats results for the callers.

The two CLI entry points expose `run(args, out, err)` methods, allowing
tests to inspect output and exit codes without terminating the JVM.

### Concurrency and thread safety

The server uses a virtual-thread-per-request executor so slow accepted
requests do not serialize all other handlers. A semaphore admits at most
the configured number of in-flight requests; a nonblocking tryAcquire
rejects excess requests, and a finally block releases accepted permits
even when processing or response writing fails. An AtomicLong assigns
request sequence numbers safely, and the seeded random failure generator
is advanced under synchronization. RequestBuckets updates the received
and rejected counts together under one lock and returns immutable,
chronologically ordered snapshots, so concurrent recording cannot lose
increments or produce partially updated buckets. Its lock is never held
while processing or sending an HTTP response. Each simulated client owns
its strategy and random generator, while the shared RetryExecutor keeps
all per-execution state local to its call. CountDownLatch coordinates the burst
start, while the outage scheduler dispatches virtual threads at absolute
deadlines without waiting for completion. The shared timeline publishes its
origin before any clients dispatch. An AtomicLong counts exact outage
receipts independently of bucket boundaries. Future.get safely collects
completed measurements before the simulation reads the server's final
bucket snapshot. Server lifecycle
operations are synchronized and each restart creates independent state.
The shared retry budget serializes credit deposits and withdrawals under
one lock, using exact decimal arithmetic for fractional tokens. The breaker
serializes window updates, state transitions, and trial reservation under its
own lock. Each admitted call has a generation-tagged permit, preventing
late completions from an old circuit epoch from changing a recovered
breaker. Neither protection holds its lock during an HTTP send or retry
delay.

### Result and attempt history

`RetryExecutor.Result` has five possible outcomes:

- `SUCCESS`
- `RETRIES_EXHAUSTED`
- `NON_RETRYABLE_FAILURE`
- `RETRY_BUDGET_EXHAUSTED`
- `CIRCUIT_OPEN`

The result contains the final response body (if available), elapsed
milliseconds, and an immutable list of completed attempts. The final HTTP
status or IOException is available through `statusCode()` or `exception()`,
respectively. Exactly one is non-null for each actual attempt. If the
breaker blocks the original request, the history is empty, attempts is
zero, and statusCode, exception, and body are null. A rejected retry
retains the last actual response or exception without inventing another
attempt.

Each `Attempt` contains its number, HTTP status or IOException, the
scheduled delay **before** that attempt, and its response's raw Retry-After
header if present. The first attempt records a delay of 0. For example,
fixed 1,000 ms delays and two initial failures produce:

| Attempt | HTTP status | Delay before |
|---------|-------------|--------------|
| 1 | 503 | 0 ms |
| 2 | 503 | 1,000 ms |
| 3 | 200 | 1,000 ms |

Elapsed time uses the monotonic clock and includes HTTP processing and
retry delays. Real elapsed time can exceed the scheduled wait because of
network processing and OS scheduling.

### Programmatic use

```java
HttpClient client = HttpClient.newHttpClient();
RetryExecutor executor = new RetryExecutor(client);

RetryExecutor.Result result = executor.execute(
        request,
        new ExponentialBackoffStrategy(1000),
        new RetryPolicy(3, 30_000)
);
```

Here `request` is a Java HttpRequest. The executor accepts an HTTP client,
an injected Clock, and an injected Sleeper for controlled testing.
Interruption is deliberately not converted into a Result.

## Testing

```bash
mvn clean test
mvn -Dtest=RetryExecutorTest test
mvn -Dtest=RetryCliTest test
mvn -Dtest=RetryBudgetTest,CircuitBreakerTest,RetryProtectionTest test
mvn -Dtest=LoadSimulationTest,RetryLabCapacityTest,RequestBucketsTest,SimulationMetricsTest test
mvn -Dtest=ArrivalScheduleTest,OutageServerTest,OutageMetricsTest,OutageSimulationTest test
```

Tests verify retryable and non-retryable outcomes, IOException recovery
and exhaustion, interruption, Retry-After values, delay caps, attempt
limits, request idempotency, result history, budget exhaustion and refill,
breaker transitions, concurrent half-open admission, guard composition,
and CLI behavior. Unit tests
script HTTP responses and advance a fake clock instead of sleeping or
relying on wall-clock timing. Jitter tests use seeded random generators.
HTTP integration tests start and stop local servers in-process using
ephemeral ports. Capacity tests hold a processing permit with latches
instead of sleeping. The simulation integration tests use zero processing
and retry delays and assert accounting invariants rather than timing
values; metrics math, outage boundaries, and arrival scheduling use
deterministic fake-clock inputs. The live outage integration test compares
traffic with and without the breaker using a short real arrival schedule;
it checks accounting and reduced load rather than exact arrival timings.

## Scope

RetryLab remains an illustrative local experiment, not a production-scale
benchmark. Capacity is measured at the HTTP handler's admission point,
not the operating system's socket queue, and processing is modeled with
a configurable delay rather than real application work. The CLI uses GET
requests. RetryLab checks request eligibility but cannot guarantee that a
remote server correctly implements idempotency.

## License

MIT License. See [LICENSE](LICENSE).
