# RetryLab

A Java-based HTTP retry simulator for exploring and comparing retry strategies
under controlled failure conditions.

RetryLab starts a local server that simulates temporary failures, then measures
how different retry strategies respond. It supports no retries, fixed delays,
exponential backoff, and exponential backoff with full jitter. It can also
simulate a concurrent burst of clients competing for limited server capacity.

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
expressed in delta-seconds and is sent only with capacity rejections.

Programmatic callers can construct a `RetryLabServer` with
`ServerMode.FirstRequests`, `ServerMode.RandomFailures`, or
`ServerMode.Capacity`, plus a port (0 assigns a free port). Starting or
restarting a server resets its admission state and time buckets.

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
JDK server does not support HTTP/2. A start gate releases all client virtual
threads together once they are ready. Capacity mode is used for every run.

| Flag | Default | Meaning |
|------|---------|---------|
| `--clients` | 200 | Number of simultaneous clients |
| `--capacity` | 20 | Maximum accepted requests in flight |
| `--strategies` | fixed,exponential,jitter | Comma-separated strategies to compare |
| `--seed` | 42 | Base seed for client retry randomness |
| `--runs` | 1 | Independent repetitions per strategy |
| `--max-attempts` | 5 | Total attempts per client, including the first |
| `--initial-delay-ms` | 100 | Starting strategy delay in milliseconds |
| `--max-delay-ms` | 30000 | Maximum effective retry delay in milliseconds |
| `--processing-ms` | 100 | Processing time per accepted request |
| `--retry-after-seconds` | absent | Optional server-requested wait on HTTP 503 |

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
  retries on the peak comparison. Buckets are still relative to server
  start, so connection setup or slow scheduling may spread initial arrivals
  into later buckets; this metric is not a count of retries only.
- **Reject %:** rejected / received, expressed as a percentage. All buckets
  (including bucket 0) contribute to the numerator and denominator.
- **Req/success:** total logical sends / successful clients, including all
  attempts by clients who eventually gave up. This measures total client
  request effort per successful completion, not the average attempts of
  successful clients alone.
- **All(ms):** elapsed time from the common start gate until the last
  client completes, whether successful or not.
- **Success / Gave up:** number of clients completing successfully and
  number that finish without a successful response.
- **p50(ms) / p95(ms):** nearest-rank completion time percentiles of
  successful clients only, measured from the common start gate.
- **Give-up p50:** nearest-rank median time to give up, calculated
  separately over unsuccessful clients.

The original bucket timeline remains unchanged, including bucket 0 and its
received/rejected counts; only the reported peak excludes it. Each ratio
is computed per run before taking the median, rather than dividing the
median counts. A ratio is undefined when its denominator is zero, and a
percentile is undefined if no clients qualify in that run. Undefined
values are omitted from the respective across-run medians, and the table
prints N/A if no run has a defined value. The separate success and give-up
counts prevent a strategy from looking fast simply because it abandons
clients quickly.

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
- **LoadSimulation** — launches virtual-thread clients together and runs
  independent trials for each strategy.
- **SimulationMetrics / SimulationSummary** — per-run measurements and
  per-metric medians across repetitions.
- **SimulationCli** — parses the simulate subcommand and formats the table.
- **RetryLabClient** — command-line entry point for individual strategies.
- **RetryComparison** — runs independent scenarios using RetryLabServer.
- **RetryExecutor** — sends requests, applies the policy and strategy,
  and returns results without printing.
- **RetryPolicy** — defines retryability, max attempts, and delay cap.
- **RetryAfter** — parses server-requested retry delays.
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
all per-execution state local to its call. CountDownLatch coordinates the
start, and Future.get safely collects completed measurements before the
simulation reads the server's final bucket snapshot. Server lifecycle
operations are synchronized and each restart creates independent state.

### Result and attempt history

`RetryExecutor.Result` has three possible outcomes:

- `SUCCESS`
- `RETRIES_EXHAUSTED`
- `NON_RETRYABLE_FAILURE`

The result contains the final response body (if available), elapsed
milliseconds, and an immutable list of completed attempts. The final HTTP
status or IOException is available through `statusCode()` or `exception()`,
respectively. Exactly one is non-null for each completed attempt.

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
mvn -Dtest=LoadSimulationTest,RetryLabCapacityTest,RequestBucketsTest,SimulationMetricsTest test
```

Tests verify retryable and non-retryable outcomes, IOException recovery
and exhaustion, interruption, Retry-After values, delay caps, attempt
limits, request idempotency, result history, and CLI behavior. Unit tests
script HTTP responses and advance a fake clock instead of sleeping or
relying on wall-clock timing. Jitter tests use seeded random generators.
HTTP integration tests start and stop local servers in-process using
ephemeral ports. Capacity tests hold a processing permit with latches
instead of sleeping. The simulation integration tests use zero processing
and retry delays and assert accounting invariants rather than timing
values; metrics math and bucket boundaries use deterministic inputs.

## Scope

RetryLab remains an illustrative local experiment, not a production-scale
benchmark. Capacity is measured at the HTTP handler's admission point,
not the operating system's socket queue, and processing is modeled with
a configurable delay rather than real application work. The CLI uses GET
requests. RetryLab checks request eligibility but cannot guarantee that a
remote server correctly implements idempotency.

## License

MIT License. See [LICENSE](LICENSE).
