package dev.retrylab;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class RetryLabServer {
    private final int failuresBeforeSuccess;
    private final int port;
    private HttpServer server;

    public RetryLabServer(int failuresBeforeSuccess, int port) {
        if (failuresBeforeSuccess < 0) {
            throw new IllegalArgumentException("Failures cannot be negative");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port");
        }
        this.failuresBeforeSuccess = failuresBeforeSuccess;
        this.port = port;
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            throw new IllegalStateException("Server is already running");
        }

        // Each start gets an independent failure counter.
        AtomicInteger requestCount = new AtomicInteger();
        HttpServer instance = HttpServer.create(
                new InetSocketAddress("127.0.0.1", port), 0
        );

        instance.createContext("/health", exchange ->
                sendResponse(exchange, 200, "RetryLab server is running"));

        instance.createContext("/simulate", exchange -> {
            if (!exchange.getRequestMethod().equals("GET")) {
                sendResponse(exchange, 405, "Method Not Allowed");
                return;
            }

            int attempt = requestCount.incrementAndGet();
            if (attempt <= failuresBeforeSuccess) {
                sendResponse(exchange, 503,
                        "Attempt " + attempt + ": Simulated failure");
            } else {
                sendResponse(exchange, 200, "Attempt " + attempt + ": Success");
            }
        });

        instance.start();
        server = instance;
    }

    public synchronized int getPort() {
        if (server == null) {
            throw new IllegalStateException("Server is not running");
        }
        return server.getAddress().getPort();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int failures = 2;
        try {
            if (args.length > 1) {
                throw new IllegalArgumentException();
            }
            if (args.length == 1) {
                failures = Integer.parseInt(args[0]);
            }
            if (failures < 0) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Usage: RetryLabServer [non-negative failures]");
            return;
        }

        RetryLabServer server = new RetryLabServer(failures, 8080);
        server.start();
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            System.out.println("RetryLab server started on port " + server.getPort());
            System.out.println("Failures before success: " + failures);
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
