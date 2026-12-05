package com.aman.llmgateway.provider.anthropic;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.provider.HttpProviderAdapter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Anthropic Messages API adapter.
 *
 * <p>Differences from OpenAI that this adapter hides:
 * <ul>
 *   <li>system prompts are a top-level {@code system} field, not a message</li>
 *   <li>{@code max_tokens} is required</li>
 *   <li>temperature tops out at 1.0, while OpenAI allows 2.0</li>
 *   <li>the reply is a list of content blocks, and stop reasons have different names</li>
 * </ul>
 */
public class AnthropicAdapter extends HttpProviderAdapter {

    private static final String API_VERSION = "2023-06-01";
    private static final double MAX_TEMPERATURE = 1.0;

    public AnthropicAdapter(String name, ProviderProperties properties, RestClient.Builder builder) {
        super(name, properties, builder);
    }

    @Override
    protected void authenticate(RestClient.Builder builder, ProviderProperties properties) {
        builder.defaultHeader("x-api-key", properties.apiKey() == null ? "" : properties.apiKey())
                .defaultHeader("anthropic-version", API_VERSION);
    }

    @Override
    public ChatCompletionResponse chat(ChatCompletionRequest request, String model) {
        AnthropicMessages.Response response =
                post("/v1/messages", toAnthropic(request, model), AnthropicMessages.Response.class);
        return toOpenAi(response);
    }

    private AnthropicMessages.Request toAnthropic(ChatCompletionRequest request, String model) {
        List<AnthropicMessages.Message> messages = request.conversation().stream()
                .map(message -> new AnthropicMessages.Message(message.role(), message.textContent()))
                .toList();
        Integer requestedMaxTokens = request.requestedMaxTokens();
        return new AnthropicMessages.Request(
                model,
                messages,
                request.systemPrompt(),
                requestedMaxTokens != null ? requestedMaxTokens : properties.maxTokens(),
                clampTemperature(request.temperature()),
                request.topP(),
                request.stop());
    }

    private Double clampTemperature(Double temperature) {
        return temperature == null ? null : Math.min(temperature, MAX_TEMPERATURE);
    }

    private ChatCompletionResponse toOpenAi(AnthropicMessages.Response response) {
        if (response.content() == null || response.content().isEmpty()) {
            throw invalidResponse("returned no content blocks", null);
        }
        String text = response.content().stream()
                .filter(block -> "text".equals(block.type()))
                .map(AnthropicMessages.ContentBlock::text)
                .collect(Collectors.joining());
        AnthropicMessages.Usage usage = response.usage();
        return ChatCompletionResponse.of(
                response.id(),
                response.model(),
                text,
                finishReason(response.stopReason()),
                usage == null ? 0 : usage.inputTokens(),
                usage == null ? 0 : usage.outputTokens());
    }

    /** Anthropic stop reasons translated to OpenAI's {@code finish_reason} values. */
    private String finishReason(String stopReason) {
        if (stopReason == null) {
            return null;
        }
        return switch (stopReason) {
            case "end_turn", "stop_sequence" -> "stop";
            case "max_tokens" -> "length";
            case "tool_use" -> "tool_calls";
            default -> stopReason;
        };
    }

    @Override
    protected Optional<String> upstreamMessage(RestClientResponseException e) {
        AnthropicMessages.ErrorEnvelope body = e.getResponseBodyAs(AnthropicMessages.ErrorEnvelope.class);
        return Optional.ofNullable(body)
                .map(AnthropicMessages.ErrorEnvelope::error)
                .map(AnthropicMessages.ErrorEnvelope.Error::message);
    }
}
