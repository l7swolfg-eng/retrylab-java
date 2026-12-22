# RetryLab

A Java-based HTTP retry simulator for exploring and comparing retry strategies
under controlled failure conditions.

RetryLab starts a local server that simulates temporary failures, then measures
how different retry strategies respond. It supports no retries, fixed delays,
exponential backoff, and exponential backoff with full jitter.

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
```

Tests verify retryable and non-retryable outcomes, IOException recovery
and exhaustion, interruption, Retry-After values, delay caps, attempt
limits, request idempotency, result history, and CLI behavior. Unit tests script HTTP responses
and advance a fake clock instead of sleeping or relying on wall-clock
timing. Jitter tests use seeded random generators. HTTP integration tests
start and stop local servers in-process using ephemeral ports, and they
also inject fake time into the executor.

## Scope

RetryLab remains an illustrative local experiment, not a production-scale
benchmark. The simulated server fails by request count rather than recovery
time. The CLI uses GET requests. RetryLab checks request eligibility but
cannot guarantee that a remote server correctly implements idempotency.

## License

MIT License. See [LICENSE](LICENSE).
