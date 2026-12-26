package dev.retrylab.server;

import dev.retrylab.time.Clock;
import dev.retrylab.time.RunTimeline;
import dev.retrylab.time.Sleeper;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Serves loopback HTTP requests using a fresh admission policy on each start. */
public class RetryLabServer {
    private final ServerMode mode;
    private final int port;
    private final Clock clock;
    private final Sleeper sleeper;
    private final RunTimeline suppliedTimeline;
    private HttpServer server;
    private ExecutorService workers;
    private RequestBuckets buckets;
    private AtomicLong outageReceived;

    /**
     * Configures the loopback endpoint without binding a socket.
     * @param failuresBeforeSuccess initial requests to reject
     * @param port loopback port, or zero to allocate one
     * @throws IllegalArgumentException if the port or initial failure count is invalid
     */
    public RetryLabServer(int failuresBeforeSuccess, int port) {
        this(new ServerMode.FirstRequests(failuresBeforeSuccess), port);
    }

    RetryLabServer(ServerMode mode, int port) {
        this(mode, port, Clock.system(), Sleeper.system());
    }

    RetryLabServer(ServerMode mode, int port, Clock clock, Sleeper sleeper) {
        this(mode, port, clock, sleeper, null);
    }

    /**
     * Configures a timed server that can share the simulation’s start timestamp.
     * @param mode server admission and failure settings
     * @param port loopback port, or zero to allocate one
     * @param clock source of elapsed time
     * @param sleeper interruptible wait implementation
     * @param timeline shared run origin, or null for a server-local origin
     * @throws IllegalArgumentException if the port is outside the TCP port range
     */
    public RetryLabServer(ServerMode mode, int port, Clock clock, Sleeper sleeper, RunTimeline timeline) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port");
        }
        this.mode = Objects.requireNonNull(mode);
        this.port = port;
        this.clock = Objects.requireNonNull(clock);
        this.sleeper = Objects.requireNonNull(sleeper);
        this.suppliedTimeline = timeline;
    }

    /**
     * Binds the loopback socket and starts a fresh set of counters and workers.
     * @throws IOException if the listener cannot bind or start
     * @throws IllegalStateException if the server is already running
     */
    public synchronized void start() throws IOException {
        if (server != null) {
            throw new IllegalStateException("Server is already running");
        }

        AtomicLong requestCount = new AtomicLong();
        RequestAdmission admission = new RequestAdmission(mode);
        RunTimeline timeline = suppliedTimeline != null ? suppliedTimeline : new RunTimeline(clock);
        if (suppliedTimeline == null) {
            timeline.start();
        }
        RequestBuckets recorder = new RequestBuckets(clock, timeline);
        AtomicLong outageCount = new AtomicLong();
        HttpServer instance = HttpServer.create(
                new InetSocketAddress("127.0.0.1", port), 1024);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

        try {
            instance.setExecutor(executor);
            instance.createContext("/health", exchange ->
                    sendResponse(exchange, 200, "RetryLab server is running"));
            instance.createContext("/simulate", exchange ->
                    handleSimulation(exchange, requestCount, admission, recorder, timeline, outageCount));

            instance.start();
            server = instance;
            workers = executor;
            buckets = recorder;
            outageReceived = outageCount;
        } catch (RuntimeException e) {
            instance.stop(0);
            executor.shutdownNow();
            throw e;
        }
    }

    private void handleSimulation(HttpExchange exchange, AtomicLong requestCount,
                                  RequestAdmission admission, RequestBuckets recorder,
                                  RunTimeline timeline, AtomicLong outageCount)
            throws IOException {
        try {
            if (!exchange.getRequestMethod().equals("GET")) {
                sendResponse(exchange, 405, "Method Not Allowed");
                return;
            }

            long arrival = clock.nanoTime();
            long attempt = requestCount.incrementAndGet();
            boolean duringOutage = mode instanceof ServerMode.Outage outage
                    && outage.window().contains(timeline.elapsedMillis(arrival));
            if (duringOutage) {
                outageCount.incrementAndGet();
            }
            // An outage rejects immediately and never occupies a processing permit.
            boolean accepted = !duringOutage && admission.tryAcquire(attempt);
            recorder.recordAt(arrival, !accepted);

            ServerMode.Capacity capacity = mode.capacitySettings();
            if (!accepted) {
                if (capacity != null && capacity.retryAfterSeconds() != null) {
                    exchange.getResponseHeaders().set("Retry-After",
                            Long.toString(capacity.retryAfterSeconds()));
                }
                sendResponse(exchange, 503, "Attempt " + attempt + ": Simulated failure");
                return;
            }

            try {
                if (capacity != null && capacity.processingMillis() > 0) {
                    sleeper.sleep(capacity.processingMillis());
                }
                sendResponse(exchange, 200, "Attempt " + attempt + ": Success");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                // Release even if processing, writing the response, or cancellation fails.
                admission.release();
            }
        } finally {
            exchange.close();
        }
    }

    /**
     * Resolves the port selected at bind time.
     * @return the active listener port
     * @throws IllegalStateException if the server is not running
     */
    public synchronized int getPort() {
        if (server == null) {
            throw new IllegalStateException("Server is not running");
        }
        return server.getAddress().getPort();
    }

    /**
     * Takes a consistent snapshot of the current run.
     * @return immutable buckets in index order, empty before startup
     */
    public synchronized List<RequestBuckets.Bucket> requestBuckets() {
        return buckets == null ? List.of() : buckets.snapshot();
    }

    /**
     * Counts attempts that arrived during the outage, including retries.
     * @return the number received so far
     */
    public synchronized long outageRequestsReceived() {
        return outageReceived == null ? 0 : outageReceived.get();
    }

    /** Stops the listener and cancels its workers if running. */
    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            workers.shutdownNow();
            server = null;
            workers = null;
        }
    }

    /**
     * Runs the standalone simulator until shutdown.
     * @param args server mode and its settings
     */
    public static void main(String[] args) {
        try {
            serve(args);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Server interrupted.");
            System.exit(1);
        } catch (IOException | RuntimeException e) {
            System.err.println("Could not run server: " + e);
            System.exit(1);
        }
    }

    private static void serve(String[] args) throws IOException, InterruptedException {
        ServerMode mode;
        try {
            mode = ServerMode.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Usage: RetryLabServer [non-negative failures]");
            System.err.println("       RetryLabServer random <failureRate> <seed>");
            System.err.println("       RetryLabServer capacity <limit> [processingMillis [retryAfterSeconds]]");
            return;
        }

        RetryLabServer server = new RetryLabServer(mode, 8080);
        server.start();
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            System.out.println("RetryLab server started on port " + server.getPort());
            System.out.println("Mode: " + mode);
            new CountDownLatch(1).await();
        } finally {
            server.stop();
        }
    }

    private static void sendResponse(
            HttpExchange exchange, int status, String message
    ) throws IOException {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);

        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
