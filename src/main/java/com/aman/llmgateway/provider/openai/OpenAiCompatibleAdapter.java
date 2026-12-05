package com.aman.llmgateway.provider.openai;

import com.aman.llmgateway.api.dto.ApiError;
import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.provider.HttpProviderAdapter;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Optional;

/**
 * Adapter for any provider that speaks the OpenAI Chat Completions API: OpenAI itself, and also
 * Groq, Together, OpenRouter, Ollama and vLLM (just point {@code base-url} at them).
 * Since the gateway's own format is OpenAI's, there is nothing to translate.
 */
public class OpenAiCompatibleAdapter extends HttpProviderAdapter {

    public OpenAiCompatibleAdapter(String name, ProviderProperties properties, RestClient.Builder builder) {
        super(name, properties, builder);
    }

    @Override
    protected void authenticate(RestClient.Builder builder, ProviderProperties properties) {
        // Self-hosted servers (Ollama, vLLM) need no key, so only send one if configured.
        if (hasApiKey(properties)) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey());
        }
    }

    private static boolean hasApiKey(ProviderProperties properties) {
        return properties.apiKey() != null && !properties.apiKey().isBlank();
    }

    @Override
    public ChatCompletionResponse chat(ChatCompletionRequest request, String model) {
        ChatCompletionResponse response = post("/chat/completions", toUpstream(request, model),
                ChatCompletionResponse.class);
        if (response.choices() == null || response.choices().isEmpty()) {
            throw invalidResponse("returned no choices", null);
        }
        return response;
    }

    /** The request as-is, but with the route's model name and without the gateway-only {@code stream} flag. */
    private ChatCompletionRequest toUpstream(ChatCompletionRequest request, String model) {
        return request.withModel(model).withoutStream();
    }

    @Override
    protected Optional<String> upstreamMessage(RestClientResponseException e) {
        ApiError body = e.getResponseBodyAs(ApiError.class);
        return Optional.ofNullable(body)
                .map(ApiError::error)
                .map(ApiError.Body::message);
    }
}
