package com.aman.llmgateway.provider;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;

/**
 * One LLM provider. Each adapter translates the gateway's OpenAI-format request to the
 * provider's native API and back, and turns every failure into a {@link ProviderException}.
 */
public interface ProviderAdapter {

    /** Stable provider name, e.g. {@code openai}. Used in headers, logs and (later) metrics. */
    String name();

    /**
     * Runs a non-streaming chat completion.
     *
     * @throws ProviderException on any provider error, timeout or connection failure
     */
    ChatCompletionResponse chat(ChatCompletionRequest request);
}
