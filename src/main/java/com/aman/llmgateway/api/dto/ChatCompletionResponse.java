package com.aman.llmgateway.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/** OpenAI {@code chat.completion} response body. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatCompletionResponse(
        String id,
        String object,
        Long created,
        String model,
        List<Choice> choices,
        Usage usage) {

    public static final String OBJECT_TYPE = "chat.completion";

    /** Builds a single-choice response. Used by adapters whose provider is not OpenAI-shaped. */
    public static ChatCompletionResponse of(String id, String model, String content, String finishReason,
                                            int promptTokens, int completionTokens) {
        Choice choice = new Choice(0, ChatMessage.assistant(content), finishReason);
        Usage usage = new Usage(promptTokens, completionTokens, promptTokens + completionTokens);
        return new ChatCompletionResponse(id, OBJECT_TYPE, Instant.now().getEpochSecond(), model,
                List.of(choice), usage);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Choice(
            Integer index,
            ChatMessage message,
            @JsonProperty("finish_reason") String finishReason) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Usage(
            @JsonProperty("prompt_tokens") int promptTokens,
            @JsonProperty("completion_tokens") int completionTokens,
            @JsonProperty("total_tokens") int totalTokens) {
    }
}
