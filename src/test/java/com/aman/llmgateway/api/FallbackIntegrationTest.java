package com.aman.llmgateway.api;

import com.aman.llmgateway.support.FakeProvider;
import com.aman.llmgateway.support.FakeProvider.Received;
import com.aman.llmgateway.support.FakeProvider.Reply;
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

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end fallback: the real gateway, routing the alias {@code chain} across three fake
 * providers that each speak their own wire format (OpenAI, Anthropic, Gemini).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class FallbackIntegrationTest {

    private static final FakeProvider OPENAI = FakeProvider.start();
    private static final FakeProvider ANTHROPIC = FakeProvider.start();
    private static final FakeProvider GEMINI = FakeProvider.start();

    @DynamicPropertySource
    static void providerProperties(DynamicPropertyRegistry registry) {
        registry.add("gateway.providers.openai.base-url", () -> OPENAI.baseUrl() + "/v1");
        registry.add("gateway.providers.openai.api-key", () -> "test-openai-key");
        registry.add("gateway.providers.anthropic.base-url", ANTHROPIC::baseUrl);
        registry.add("gateway.providers.anthropic.api-key", () -> "test-anthropic-key");
        registry.add("gateway.providers.gemini.base-url", GEMINI::baseUrl);
        registry.add("gateway.providers.gemini.api-key", () -> "test-gemini-key");
        for (String provider : new String[] {"openai", "anthropic", "gemini"}) {
            registry.add("gateway.providers." + provider + ".read-timeout", () -> "300ms");
        }
        registry.add("gateway.routes.chain[0]", () -> "openai/gpt-4o-mini");
        registry.add("gateway.routes.chain[1]", () -> "anthropic/claude-haiku-4-5");
        registry.add("gateway.routes.chain[2]", () -> "gemini/gemini-2.0-flash");
        registry.add("gateway.resilience.retry.initial-backoff", () -> "10ms");
    }

    @AfterAll
    static void stopFakes() {
        OPENAI.close();
        ANTHROPIC.close();
        GEMINI.close();
    }

    @Autowired
    RestTestClient client;

    @Autowired
    CircuitBreakerRegistry circuitBreakers;

    private static final String REQUEST = """
            {"model": "chain",
             "messages": [{"role": "system", "content": "Be brief"},
                          {"role": "user", "content": "Say hi"},
                          {"role": "assistant", "content": "Hi"},
                          {"role": "user", "content": "Again"}],
             "temperature": 1.5,
             "max_tokens": 50,
             "stop": "END"}
            """;

    private static final String ANTHROPIC_REPLY = """
            {"id": "msg_1", "type": "message", "role": "assistant", "model": "claude-haiku-4-5-20251001",
             "content": [{"type": "text", "text": "Hello from Claude"}],
             "stop_reason": "end_turn", "usage": {"input_tokens": 12, "output_tokens": 4}}
            """;

    private static final String GEMINI_REPLY = """
            {"candidates": [{"content": {"role": "model", "parts": [{"text": "Hello from Gemini"}]},
                             "finishReason": "MAX_TOKENS"}],
             "usageMetadata": {"promptTokenCount": 8, "candidatesTokenCount": 5, "totalTokenCount": 13},
             "modelVersion": "gemini-2.0-flash-001", "responseId": "resp-1"}
            """;

    @BeforeEach
    void reset() {
        OPENAI.reset();
        ANTHROPIC.reset();
        GEMINI.reset();
        // Breakers live as long as the application context, so failures from one test
        // must not open a circuit for the next.
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    private RestTestClient.ResponseSpec post(String body) {
        return client.post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    @Test
    void fallsBackToAnthropicAndTranslatesBothWays() {
        OPENAI.alwaysReply(Reply.status(503, "{}"));
        ANTHROPIC.alwaysReply(Reply.ok(ANTHROPIC_REPLY));

        post(REQUEST)
                .expectStatus().isOk()
                .expectHeader().valueEquals("x-gateway-provider", "anthropic")
                .expectHeader().valueEquals("x-gateway-model", "claude-haiku-4-5")
                .expectHeader().valueEquals("x-gateway-attempts", "2")
                .expectBody()
                .jsonPath("$.object").isEqualTo("chat.completion")
                .jsonPath("$.choices[0].message.content").isEqualTo("Hello from Claude")
                .jsonPath("$.choices[0].finish_reason").isEqualTo("stop")
                .jsonPath("$.usage.prompt_tokens").isEqualTo(12)
                .jsonPath("$.usage.completion_tokens").isEqualTo(4)
                .jsonPath("$.usage.total_tokens").isEqualTo(16);

        assertThat(OPENAI.callCount()).as("503 is retried once before falling back").isEqualTo(2);
        assertThat(GEMINI.callCount()).isZero();

        Received upstream = ANTHROPIC.lastRequest();
        assertThat(upstream.path()).isEqualTo("/v1/messages");
        assertThat(upstream.header("x-api-key")).isEqualTo("test-anthropic-key");
        assertThat(upstream.header("anthropic-version")).isNotBlank();
        assertThat(upstream.body())
                .contains("\"model\":\"claude-haiku-4-5\"")
                .contains("\"system\":\"Be brief\"")          // system prompt moved out of messages
                .doesNotContain("\"role\":\"system\"")
                .contains("\"max_tokens\":50")
                .contains("\"temperature\":1.0")             // clamped to Anthropic's maximum
                .contains("\"stop_sequences\":[\"END\"]");
    }

    @Test
    void fallsThroughToGeminiAndTranslatesBothWays() {
        OPENAI.alwaysReply(Reply.status(429, "{}"));
        ANTHROPIC.alwaysReply(Reply.status(529, """
                {"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}}
                """));
        GEMINI.alwaysReply(Reply.ok(GEMINI_REPLY));

        post(REQUEST)
                .expectStatus().isOk()
                .expectHeader().valueEquals("x-gateway-provider", "gemini")
                .expectHeader().valueEquals("x-gateway-attempts", "3")
                .expectBody()
                .jsonPath("$.id").isEqualTo("resp-1")
                .jsonPath("$.choices[0].message.content").isEqualTo("Hello from Gemini")
                .jsonPath("$.choices[0].finish_reason").isEqualTo("length")
                .jsonPath("$.usage.total_tokens").isEqualTo(13);

        assertThat(OPENAI.callCount()).as("429 is not retried").isEqualTo(1);
        assertThat(ANTHROPIC.callCount()).as("5xx is retried once").isEqualTo(2);

        Received upstream = GEMINI.lastRequest();
        assertThat(upstream.path()).isEqualTo("/models/gemini-2.0-flash:generateContent");
        assertThat(upstream.header("x-goog-api-key")).isEqualTo("test-gemini-key");
        assertThat(upstream.body())
                .contains("\"systemInstruction\"")
                .contains("\"role\":\"model\"")             // assistant renamed
                .doesNotContain("\"role\":\"assistant\"")
                .contains("\"maxOutputTokens\":50")
                .contains("\"stopSequences\":[\"END\"]");
    }

    @Test
    void badRequestGoesBackToTheCallerWithoutFallback() {
        OPENAI.alwaysReply(Reply.status(400, """
                {"error": {"message": "max_tokens is too large", "type": "invalid_request_error"}}
                """));

        post(REQUEST)
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error.message").isEqualTo("max_tokens is too large")
                .jsonPath("$.error.type").isEqualTo("invalid_request_error");

        assertThat(OPENAI.callCount()).isEqualTo(1);
        assertThat(ANTHROPIC.callCount()).isZero();
        assertThat(GEMINI.callCount()).isZero();
    }

    @Test
    void allProvidersFailingIs503ListingEachAttempt() {
        OPENAI.alwaysReply(Reply.status(500, "{}"));
        ANTHROPIC.alwaysReply(Reply.status(401, """
                {"type": "error", "error": {"type": "authentication_error",
                                            "message": "invalid x-api-key sk-ant-secret123"}}
                """));
        GEMINI.alwaysReply(Reply.status(503, "{}"));

        post(REQUEST)
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("x-gateway-attempts", "3")
                .expectBody()
                .jsonPath("$.error.type").isEqualTo("api_error")
                .jsonPath("$.error.code").isEqualTo("all_providers_failed")
                .jsonPath("$.error.message").value(String.class, m -> assertThat(m)
                        .contains("openai/gpt-4o-mini: server_error")
                        .contains("anthropic/claude-haiku-4-5: auth")
                        .contains("gemini/gemini-2.0-flash: server_error")
                        .doesNotContain("sk-ant"));
    }

    @Test
    void allRateLimitedIs503WithTheShortestRetryAfter() {
        OPENAI.alwaysReply(Reply.status(429, "{}").withHeader("Retry-After", "30"));
        ANTHROPIC.alwaysReply(Reply.status(429, "{}").withHeader("Retry-After", "5"));
        GEMINI.alwaysReply(Reply.status(429, "{}"));

        post(REQUEST)
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "5");
    }

    @Test
    void allTimingOutIs504() {
        String slow = "{}";
        OPENAI.alwaysReply(Reply.ok(slow).afterDelay(Duration.ofSeconds(1)));
        ANTHROPIC.alwaysReply(Reply.ok(slow).afterDelay(Duration.ofSeconds(1)));
        GEMINI.alwaysReply(Reply.ok(slow).afterDelay(Duration.ofSeconds(1)));

        post(REQUEST)
                .expectStatus().isEqualTo(504)
                .expectBody().jsonPath("$.error.code").isEqualTo("all_providers_timed_out");
    }

    @Test
    void singleProviderRequestReturnsThatProvidersError() {
        ANTHROPIC.alwaysReply(Reply.status(500, "{}"));

        post(REQUEST.replace("\"chain\"", "\"anthropic/claude-sonnet-4-5\""))
                .expectStatus().isEqualTo(502)
                .expectHeader().valueEquals("x-gateway-provider", "anthropic")
                .expectHeader().valueEquals("x-gateway-attempts", "1")
                .expectBody().jsonPath("$.error.code").isEqualTo("provider_error");

        assertThat(OPENAI.callCount()).isZero();
    }
}
