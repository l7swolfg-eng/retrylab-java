package dev.retrylab;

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

public class RetryLabServer {
    private final ServerMode mode;
    private final int port;
    private final Clock clock;
    private final Sleeper sleeper;
    private HttpServer server;
    private ExecutorService workers;
    private RequestBuckets buckets;

    public RetryLabServer(int failuresBeforeSuccess, int port) {
        this(new ServerMode.FirstRequests(failuresBeforeSuccess), port);
    }

    public RetryLabServer(ServerMode mode, int port) {
        this(mode, port, Clock.system(), Sleeper.system());
    }

    public RetryLabServer(ServerMode mode, int port, Clock clock, Sleeper sleeper) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port");
        }
        this.mode = Objects.requireNonNull(mode);
        this.port = port;
        this.clock = Objects.requireNonNull(clock);
        this.sleeper = Objects.requireNonNull(sleeper);
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            throw new IllegalStateException("Server is already running");
        }

        AtomicLong requestCount = new AtomicLong();
        RequestAdmission admission = new RequestAdmission(mode);
        RequestBuckets recorder = new RequestBuckets(clock);
        HttpServer instance = HttpServer.create(
                new InetSocketAddress("127.0.0.1", port), 1024);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

        try {
            instance.setExecutor(executor);
            instance.createContext("/health", exchange ->
                    sendResponse(exchange, 200, "RetryLab server is running"));
            instance.createContext("/simulate", exchange ->
                    handleSimulation(exchange, requestCount, admission, recorder));

            instance.start();
            server = instance;
            workers = executor;
            buckets = recorder;
        } catch (RuntimeException e) {
            instance.stop(0);
            executor.shutdownNow();
            throw e;
        }
    }

    private void handleSimulation(HttpExchange exchange, AtomicLong requestCount,
                                  RequestAdmission admission, RequestBuckets recorder)
            throws IOException {
        try {
            if (!exchange.getRequestMethod().equals("GET")) {
                sendResponse(exchange, 405, "Method Not Allowed");
                return;
            }

            long arrival = clock.nanoTime();
            long attempt = requestCount.incrementAndGet();
            boolean accepted = admission.tryAcquire(attempt);
            recorder.recordAt(arrival, !accepted);

            if (!accepted) {
                if (mode instanceof ServerMode.Capacity capacity
                        && capacity.retryAfterSeconds() != null) {
                    exchange.getResponseHeaders().set("Retry-After",
                            Long.toString(capacity.retryAfterSeconds()));
                }
                sendResponse(exchange, 503, "Attempt " + attempt + ": Simulated failure");
                return;
            }

            try {
                if (mode instanceof ServerMode.Capacity capacity
                        && capacity.processingMillis() > 0) {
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

    public synchronized int getPort() {
        if (server == null) {
            throw new IllegalStateException("Server is not running");
        }
        return server.getAddress().getPort();
    }

    public synchronized List<RequestBuckets.Bucket> requestBuckets() {
        return buckets == null ? List.of() : buckets.snapshot();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            workers.shutdownNow();
            server = null;
            workers = null;
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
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
