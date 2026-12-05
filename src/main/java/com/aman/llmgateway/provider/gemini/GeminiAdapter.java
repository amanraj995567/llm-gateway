package com.aman.llmgateway.provider.gemini;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.provider.HttpProviderAdapter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Google Gemini adapter ({@code POST /models/{model}:generateContent}).
 *
 * <p>Differences from OpenAI that this adapter hides:
 * <ul>
 *   <li>the model is part of the URL, not the body</li>
 *   <li>messages are {@code contents}, the assistant role is called {@code model},
 *       and system prompts go in {@code systemInstruction}</li>
 *   <li>sampling settings live under {@code generationConfig}</li>
 *   <li>replies are candidates made of parts, with SCREAMING_CASE finish reasons</li>
 * </ul>
 */
public class GeminiAdapter extends HttpProviderAdapter {

    public GeminiAdapter(String name, ProviderProperties properties, RestClient.Builder builder) {
        super(name, properties, builder);
    }

    @Override
    protected void authenticate(RestClient.Builder builder, ProviderProperties properties) {
        builder.defaultHeader("x-goog-api-key", properties.apiKey() == null ? "" : properties.apiKey());
    }

    @Override
    public ChatCompletionResponse chat(ChatCompletionRequest request, String model) {
        // The model name goes in the path, so encode it rather than trusting caller input.
        String uri = "/models/" + UriUtils.encodePathSegment(model, StandardCharsets.UTF_8) + ":generateContent";
        GeminiMessages.Response response = post(uri, toGemini(request), GeminiMessages.Response.class);
        return toOpenAi(response, model);
    }

    private GeminiMessages.Request toGemini(ChatCompletionRequest request) {
        List<GeminiMessages.Content> contents = request.conversation().stream()
                .map(message -> GeminiMessages.Content.of(geminiRole(message.role()), message.textContent()))
                .toList();

        String systemPrompt = request.systemPrompt();
        GeminiMessages.Content systemInstruction = systemPrompt == null
                ? null
                : GeminiMessages.Content.of(null, systemPrompt);

        var config = new GeminiMessages.GenerationConfig(
                request.temperature(),
                request.topP(),
                request.requestedMaxTokens(),
                request.stop());
        return new GeminiMessages.Request(contents, systemInstruction, config);
    }

    private String geminiRole(String openAiRole) {
        return "assistant".equals(openAiRole) ? "model" : "user";
    }

    private ChatCompletionResponse toOpenAi(GeminiMessages.Response response, String model) {
        if (response.candidates() == null || response.candidates().isEmpty()) {
            // Gemini returns zero candidates when a safety filter blocks the prompt.
            throw invalidResponse("returned no candidates (the prompt may have been blocked)", null);
        }
        GeminiMessages.Candidate candidate = response.candidates().getFirst();
        String text = textOf(candidate);
        var usage = response.usageMetadata();
        return ChatCompletionResponse.of(
                response.responseId() != null ? response.responseId() : "chatcmpl-" + UUID.randomUUID(),
                response.modelVersion() != null ? response.modelVersion() : model,
                text,
                finishReason(candidate.finishReason()),
                usage == null ? 0 : orZero(usage.promptTokenCount()),
                usage == null ? 0 : orZero(usage.candidatesTokenCount()));
    }

    private String textOf(GeminiMessages.Candidate candidate) {
        if (candidate.content() == null || candidate.content().parts() == null) {
            return "";
        }
        return candidate.content().parts().stream()
                .map(GeminiMessages.Part::text)
                .filter(part -> part != null)
                .collect(Collectors.joining());
    }

    private int orZero(Integer value) {
        return value == null ? 0 : value;
    }

    /** Gemini finish reasons translated to OpenAI's {@code finish_reason} values. */
    private String finishReason(String geminiReason) {
        if (geminiReason == null) {
            return null;
        }
        return switch (geminiReason) {
            case "STOP" -> "stop";
            case "MAX_TOKENS" -> "length";
            case "SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "RECITATION" -> "content_filter";
            default -> geminiReason.toLowerCase();
        };
    }

    @Override
    protected Optional<String> upstreamMessage(RestClientResponseException e) {
        GeminiMessages.ErrorEnvelope body = e.getResponseBodyAs(GeminiMessages.ErrorEnvelope.class);
        return Optional.ofNullable(body)
                .map(GeminiMessages.ErrorEnvelope::error)
                .map(GeminiMessages.ErrorEnvelope.Error::message);
    }
}
