package com.aman.llmgateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Everything under {@code gateway.*} in application.yaml.
 *
 * @param providers       configured providers, keyed by the name used in routes and headers
 * @param routes          model alias -> ordered fallback chain of {@code "provider/model"} entries
 * @param defaultProvider provider used when the requested model is not an alias
 * @param requestDeadline total time budget for one client request, across all providers and retries
 */
@Validated
@ConfigurationProperties("gateway")
public record GatewayProperties(
        @NotEmpty Map<String, @Valid ProviderProperties> providers,
        @DefaultValue Map<String, @NotEmpty List<String>> routes,
        @NotBlank @DefaultValue("openai") String defaultProvider,
        @NotNull @DefaultValue("90s") Duration requestDeadline,
        @NotNull @Valid @DefaultValue ResilienceProperties resilience) {

    /** The wire protocol a provider speaks, which decides the adapter used for it. */
    public enum ProviderType {
        /** OpenAI Chat Completions, also spoken by Groq, Together, OpenRouter, Ollama, vLLM. */
        OPENAI,
        /** Anthropic Messages API. */
        ANTHROPIC,
        /** Google Gemini generateContent API. */
        GEMINI
    }

    /**
     * @param enabled         false drops the provider at startup, so routes can list providers
     *                        this environment has no key for
     * @param maxTokens       completion cap sent when the caller doesn't set one
     *                        (Anthropic requires it; for the others it is a safety net)
     */
    public record ProviderProperties(
            @NotNull ProviderType type,
            @NotBlank String baseUrl,
            String apiKey,
            @DefaultValue("true") boolean enabled,
            @NotNull @DefaultValue("2s") Duration connectTimeout,
            @NotNull @DefaultValue("60s") Duration readTimeout,
            @Positive @DefaultValue("1024") int maxTokens) {
    }

    public record ResilienceProperties(
            @NotNull @Valid @DefaultValue RetryProperties retry,
            @NotNull @Valid @DefaultValue CircuitBreakerProperties circuitBreaker) {
    }

    /**
     * Retries are per provider and only for transient failures
     * (see {@link com.aman.llmgateway.execution.FailureHandling}).
     *
     * @param maxAttempts     total attempts per provider, so 2 means one retry
     * @param randomizedWait  jitter factor, 0.5 meaning +/-50% of the computed backoff
     */
    public record RetryProperties(
            @Positive @DefaultValue("2") int maxAttempts,
            @NotNull @DefaultValue("200ms") Duration initialBackoff,
            @DefaultValue("2.0") double backoffMultiplier,
            @DefaultValue("0.5") double randomizedWait) {
    }

    /**
     * One breaker per provider. A breaker opens after enough failures and then fails fast,
     * so requests skip the broken provider instead of waiting for it to time out.
     *
     * @param failureRateThreshold       percentage of failed calls that opens the breaker
     * @param slidingWindowSize          number of recent calls the rate is computed over
     * @param minimumNumberOfCalls       calls needed before the rate is computed at all
     * @param waitDurationInOpenState    how long the breaker stays open before a half-open trial
     * @param permittedCallsInHalfOpen   trial calls allowed while half-open
     */
    public record CircuitBreakerProperties(
            @DefaultValue("50") float failureRateThreshold,
            @Positive @DefaultValue("20") int slidingWindowSize,
            @Positive @DefaultValue("10") int minimumNumberOfCalls,
            @NotNull @DefaultValue("20s") Duration waitDurationInOpenState,
            @Positive @DefaultValue("3") int permittedCallsInHalfOpen) {
    }
}
