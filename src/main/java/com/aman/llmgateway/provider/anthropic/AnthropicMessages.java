package com.aman.llmgateway.provider.anthropic;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/** Wire format of the Anthropic Messages API ({@code POST /v1/messages}). */
final class AnthropicMessages {

    private AnthropicMessages() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Request(
            String model,
            List<Message> messages,
            String system,
            @JsonProperty("max_tokens") int maxTokens,
            Double temperature,
            @JsonProperty("top_p") Double topP,
            @JsonProperty("stop_sequences") List<String> stopSequences) {
    }

    record Message(String role, String content) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(
            String id,
            String model,
            List<ContentBlock> content,
            @JsonProperty("stop_reason") String stopReason,
            Usage usage) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ContentBlock(String type, String text) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Usage(
            @JsonProperty("input_tokens") int inputTokens,
            @JsonProperty("output_tokens") int outputTokens) {
    }

    /** Anthropic error envelope: {@code {"type": "error", "error": {"type", "message"}}}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorEnvelope(Error error) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Error(String type, String message) {
        }
    }
}
