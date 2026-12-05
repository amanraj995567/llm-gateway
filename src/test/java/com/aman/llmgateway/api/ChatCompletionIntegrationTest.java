package com.aman.llmgateway.api;

import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end: real gateway on a random port, calling a fake OpenAI server running in this JVM.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class ChatCompletionIntegrationTest {

    private static final FakeOpenAi FAKE = FakeOpenAi.start();

    @DynamicPropertySource
    static void providerProperties(DynamicPropertyRegistry registry) {
        registry.add("gateway.providers.openai.base-url", () -> FAKE.baseUrl() + "/v1");
        registry.add("gateway.providers.openai.api-key", () -> "test-key");
        registry.add("gateway.providers.openai.read-timeout", () -> "500ms");
    }

    @AfterAll
    static void stopFake() {
        FAKE.stop();
    }

    @Autowired
    RestTestClient client;

    private static final String VALID_REQUEST = """
            {"model": "gpt-4o-mini",
             "messages": [{"role": "user", "content": "Say hi"}],
             "temperature": 0.2,
             "stop": "END"}
            """;

    private static final String OPENAI_REPLY = """
            {"id": "chatcmpl-123", "object": "chat.completion", "created": 1733400000,
             "model": "gpt-4o-mini-2024-07-18", "system_fingerprint": "fp_x",
             "choices": [{"index": 0, "logprobs": null, "finish_reason": "stop",
                          "message": {"role": "assistant", "content": "Hi!", "refusal": null}}],
             "usage": {"prompt_tokens": 9, "completion_tokens": 2, "total_tokens": 11}}
            """;

    @Autowired
    CircuitBreakerRegistry circuitBreakers;

    @BeforeEach
    void reset() {
        FAKE.reset();
        // Breakers outlive a test, so failures from one test must not open a circuit for the next.
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private RestTestClient.ResponseSpec post(String body) {
        return client.post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    @Test
    void forwardsRequestAndReturnsProviderResponse() {
        FAKE.respond(200, OPENAI_REPLY, Map.of(), Duration.ZERO);

        post(VALID_REQUEST)
                .expectStatus().isOk()
                .expectHeader().valueEquals("x-gateway-provider", "openai")
                .expectHeader().exists("x-request-id")
                .expectBody()
                .jsonPath("$.id").isEqualTo("chatcmpl-123")
                .jsonPath("$.object").isEqualTo("chat.completion")
                .jsonPath("$.choices[0].message.role").isEqualTo("assistant")
                .jsonPath("$.choices[0].message.content").isEqualTo("Hi!")
                .jsonPath("$.choices[0].finish_reason").isEqualTo("stop")
                .jsonPath("$.usage.total_tokens").isEqualTo(11);

        FakeOpenAi.Received upstream = FAKE.lastRequest();
        assertThat(upstream.path()).isEqualTo("/v1/chat/completions");
        assertThat(upstream.authorization()).isEqualTo("Bearer test-key");
        assertThat(upstream.body())
                .contains("\"model\":\"gpt-4o-mini\"")
                .contains("\"content\":\"Say hi\"")
                .contains("\"stop\":[\"END\"]")       // single string normalized to a list
                .doesNotContain("null")                // unset fields aren't sent upstream
                .doesNotContain("stream");
    }

    @Test
    void echoesCallerRequestId() {
        FAKE.respond(200, OPENAI_REPLY, Map.of(), Duration.ZERO);

        client.post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("x-request-id", "my-trace-42")
                .body(VALID_REQUEST)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("x-request-id", "my-trace-42");
    }

    @Test
    void rejectsInvalidRequestWithoutCallingProvider() {
        post("""
                {"model": "gpt-4o-mini", "messages": [], "temperature": 5}
                """)
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error.type").isEqualTo("invalid_request_error")
                .jsonPath("$.error.message").value(String.class, m -> assertThat(m)
                        .contains("messages").contains("temperature"));

        assertThat(FAKE.callCount()).isZero();
    }

    @Test
    void rejectsMalformedJson() {
        post("{not json")
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.type").isEqualTo("invalid_request_error");
    }

    @Test
    void rejectsStreamingForNow() {
        post("""
                {"model": "gpt-4o-mini", "stream": true,
                 "messages": [{"role": "user", "content": "hi"}]}
                """)
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error.param").isEqualTo("stream")
                .jsonPath("$.error.code").isEqualTo("unsupported_feature");

        assertThat(FAKE.callCount()).isZero();
    }

    @Test
    void passesThroughProviderBadRequest() {
        FAKE.respond(404, """
                {"error": {"message": "The model `gpt-9` does not exist", "type": "invalid_request_error",
                           "param": null, "code": "model_not_found"}}
                """, Map.of(), Duration.ZERO);

        post(VALID_REQUEST)
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.error.message").isEqualTo("The model `gpt-9` does not exist")
                .jsonPath("$.error.type").isEqualTo("invalid_request_error");
    }

    @Test
    void providerServerErrorBecomes502() {
        FAKE.respond(500, "oops", Map.of(), Duration.ZERO);

        post(VALID_REQUEST)
                .expectStatus().isEqualTo(502)
                .expectHeader().valueEquals("x-gateway-provider", "openai")
                .expectBody()
                .jsonPath("$.error.type").isEqualTo("api_error")
                .jsonPath("$.error.code").isEqualTo("provider_error");
    }

    @Test
    void providerAuthFailureDoesNotLeakProviderMessage() {
        FAKE.respond(401, """
                {"error": {"message": "Incorrect API key provided: sk-abc***xyz", "type": "invalid_request_error"}}
                """, Map.of(), Duration.ZERO);

        post(VALID_REQUEST)
                .expectStatus().isEqualTo(502)
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("provider_auth_failed")
                .jsonPath("$.error.message").value(String.class, m -> assertThat(m).doesNotContain("sk-"));
    }

    @Test
    void providerRateLimitBecomes503WithRetryAfter() {
        FAKE.respond(429, "{}", Map.of("Retry-After", "7"), Duration.ZERO);

        post(VALID_REQUEST)
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "7")
                .expectBody().jsonPath("$.error.code").isEqualTo("provider_rate_limited");
    }

    @Test
    void slowProviderBecomes504() {
        FAKE.respond(200, OPENAI_REPLY, Map.of(), Duration.ofMillis(1500)); // read-timeout is 500ms

        post(VALID_REQUEST)
                .expectStatus().isEqualTo(504)
                .expectBody().jsonPath("$.error.code").isEqualTo("provider_timeout");
    }

    /** Minimal stand-in for the OpenAI API: returns a canned response and records what it received. */
    static final class FakeOpenAi {

        record Received(String path, String authorization, String body) {
        }

        record Canned(int status, String body, Map<String, String> headers, Duration delay) {
        }

        private final HttpServer server;
        private final AtomicReference<Canned> canned = new AtomicReference<>();
        private final AtomicReference<Received> last = new AtomicReference<>();
        private final AtomicInteger calls = new AtomicInteger();

        private FakeOpenAi(HttpServer server) {
            this.server = server;
        }

        static FakeOpenAi start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeOpenAi fake = new FakeOpenAi(server);
                server.createContext("/", exchange -> {
                    fake.calls.incrementAndGet();
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    fake.last.set(new Received(exchange.getRequestURI().getPath(),
                            exchange.getRequestHeaders().getFirst("Authorization"), body));
                    Canned c = fake.canned.get();
                    try {
                        Thread.sleep(c.delay());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    byte[] out = c.body().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    c.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
                    try {
                        exchange.sendResponseHeaders(c.status(), out.length);
                        exchange.getResponseBody().write(out);
                    } catch (IOException ignored) {
                        // Gateway gave up (timeout test) and closed the connection.
                    }
                    exchange.close();
                });
                server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
                server.start();
                return fake;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void respond(int status, String body, Map<String, String> headers, Duration delay) {
            canned.set(new Canned(status, body, headers, delay));
        }

        void reset() {
            canned.set(null);
            last.set(null);
            calls.set(0);
        }

        Received lastRequest() {
            return last.get();
        }

        int callCount() {
            return calls.get();
        }

        void stop() {
            server.stop(0);
        }
    }
}
