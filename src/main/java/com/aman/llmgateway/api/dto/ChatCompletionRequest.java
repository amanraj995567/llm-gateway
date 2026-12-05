package com.aman.llmgateway.api.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;

import java.util.List;

/**
 * OpenAI {@code POST /v1/chat/completions} request body.
 * This is the gateway's normalized format: every provider adapter translates from it.
 * Fields the gateway doesn't model yet (tools, response_format, ...) are ignored.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatCompletionRequest(
        @NotBlank String model,
        @NotEmpty List<@Valid ChatMessage> messages,
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @JsonProperty("top_p") @DecimalMin("0.0") @DecimalMax("1.0") Double topP,
        @JsonProperty("max_tokens") @Positive Integer maxTokens,
        @JsonProperty("max_completion_tokens") @Positive Integer maxCompletionTokens,
        @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY) List<String> stop,
        @Positive Integer n,
        @JsonProperty("presence_penalty") @DecimalMin("-2.0") @DecimalMax("2.0") Double presencePenalty,
        @JsonProperty("frequency_penalty") @DecimalMin("-2.0") @DecimalMax("2.0") Double frequencyPenalty,
        Long seed,
        String user,
        Boolean stream) {

    /** Copy of this request with {@code stream} removed, for sending upstream as a non-streaming call. */
    public ChatCompletionRequest withoutStream() {
        return new ChatCompletionRequest(model, messages, temperature, topP, maxTokens, maxCompletionTokens,
                stop, n, presencePenalty, frequencyPenalty, seed, user, null);
    }
}
