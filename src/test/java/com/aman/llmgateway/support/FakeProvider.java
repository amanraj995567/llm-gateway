package com.aman.llmgateway.support;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A scriptable stand-in for an LLM provider: a real HTTP server on a random local port that
 * replies with whatever the test tells it to and records what it received.
 *
 * <p>Used instead of mocking the adapters, so tests exercise the real HTTP client, timeouts,
 * JSON serialization and error handling.
 */
public final class FakeProvider implements AutoCloseable {

    /** What the fake should reply. */
    public record Reply(int status, String body, Map<String, String> headers, Duration delay) {

        public static Reply ok(String json) {
            return new Reply(200, json, Map.of(), Duration.ZERO);
        }

        public static Reply status(int status, String body) {
            return new Reply(status, body, Map.of(), Duration.ZERO);
        }

        public Reply withHeader(String name, String value) {
            return new Reply(status, body, Map.of(name, value), delay);
        }

        /** Makes the fake answer slowly, to trigger the gateway's read timeout. */
        public Reply afterDelay(Duration delay) {
            return new Reply(status, body, headers, delay);
        }
    }

    /** A request the fake received. */
    public record Received(String path, Map<String, String> headers, String body) {

        public String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    private final HttpServer server;
    private final ConcurrentLinkedQueue<Reply> queued = new ConcurrentLinkedQueue<>();
    private final AtomicReference<Reply> standing = new AtomicReference<>();
    private final ConcurrentLinkedQueue<Received> received = new ConcurrentLinkedQueue<>();

    private FakeProvider(HttpServer server) {
        this.server = server;
    }

    public static FakeProvider start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            FakeProvider fake = new FakeProvider(server);
            server.createContext("/", fake::handle);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.start();
            return fake;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Reply used for every call that has no queued reply waiting. */
    public FakeProvider alwaysReply(Reply reply) {
        standing.set(reply);
        return this;
    }

    /** Replies used for the next calls, in order, before falling back to {@link #alwaysReply}. */
    public FakeProvider replyOnce(Reply... replies) {
        queued.addAll(List.of(replies));
        return this;
    }

    public List<Received> requests() {
        return List.copyOf(received);
    }

    public Received lastRequest() {
        return received.stream().reduce((first, second) -> second).orElseThrow();
    }

    public int callCount() {
        return received.size();
    }

    public void reset() {
        queued.clear();
        standing.set(null);
        received.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> headers = exchange.getRequestHeaders().entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(
                        e -> e.getKey().toLowerCase(),
                        e -> String.join(",", e.getValue())));
        received.add(new Received(exchange.getRequestURI().getPath(), headers, body));

        Reply reply = queued.poll();
        if (reply == null) {
            reply = standing.get();
        }
        if (reply == null) {
            throw new IllegalStateException("FakeProvider got a call with no reply configured");
        }
        sleep(reply.delay());

        byte[] out = reply.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        reply.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        try {
            exchange.sendResponseHeaders(reply.status(), out.length);
            exchange.getResponseBody().write(out);
        } catch (IOException ignored) {
            // The gateway timed out and closed the connection; nothing to send to.
        }
        exchange.close();
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
