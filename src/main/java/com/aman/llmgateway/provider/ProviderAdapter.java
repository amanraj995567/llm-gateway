package com.aman.llmgateway.provider;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;

import java.time.Duration;

/**
 * One LLM provider. Each adapter translates the gateway's OpenAI-format request to the
 * provider's native API and back, and turns every failure into a {@link ProviderException}.
 */
public interface ProviderAdapter {

    /** Stable provider name, e.g. {@code openai}. Used in routes, headers, logs and metrics. */
    String name();

    /**
     * Runs a non-streaming chat completion.
     *
     * @param request the client's request, in OpenAI format
     * @param model   the provider's own model name, taken from the route
     *                (the request's {@code model} field holds the alias the client asked for)
     * @throws ProviderException on any provider error, timeout or connection failure
     */
    ChatCompletionResponse chat(ChatCompletionRequest request, String model);

    /**
     * The longest one {@link #chat} call can take before the adapter's own timeouts end it,
     * or null if it has none. When the request has less time left than this, the gateway
     * enforces the shorter limit itself.
     */
    default Duration maxCallDuration() {
        return null;
    }
}
