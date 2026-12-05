package com.aman.llmgateway.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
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

    public static ChatMessage assistant(String content) {
        return new ChatMessage("assistant", content, null);
    }

    /** True for the instruction roles, which some providers take as a separate field. */
    @JsonIgnore
    public boolean isSystem() {
        return "system".equals(role) || "developer".equals(role);
    }

    /** Content as plain text, never null. */
    @JsonIgnore
    public String textContent() {
        return content == null ? "" : content;
    }
}
