package com.aman.llmgateway.provider.gemini;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** Wire format of the Gemini {@code generateContent} API. */
final class GeminiMessages {

    private GeminiMessages() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Request(
            List<Content> contents,
            Content systemInstruction,
            GenerationConfig generationConfig) {
    }

    /** A conversation turn. {@code role} is {@code user} or {@code model}, and null for instructions. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Content(String role, List<Part> parts) {

        static Content of(String role, String text) {
            return new Content(role, List.of(new Part(text)));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Part(String text) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record GenerationConfig(
            Double temperature,
            Double topP,
            Integer maxOutputTokens,
            List<String> stopSequences) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Response(
            List<Candidate> candidates,
            UsageMetadata usageMetadata,
            String modelVersion,
            String responseId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Candidate(Content content, String finishReason) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record UsageMetadata(
            Integer promptTokenCount,
            Integer candidatesTokenCount,
            Integer totalTokenCount) {
    }

    /** Google error envelope: {@code {"error": {"code", "message", "status"}}}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorEnvelope(Error error) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        record Error(Integer code, String message, String status) {
        }
    }
}
