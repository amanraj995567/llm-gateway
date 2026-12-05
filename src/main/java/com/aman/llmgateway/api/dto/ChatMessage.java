package com.aman.llmgateway.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * One message in an OpenAI-format conversation.
 * Phase 1 supports plain-text content only (no image parts or tool calls).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChatMessage(
        @NotBlank
        @Pattern(regexp = "system|developer|user|assistant",
                message = "must be one of: system, developer, user, assistant")
        String role,
        String content,
        String name) {
}
