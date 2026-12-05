package com.aman.llmgateway.api.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * OpenAI error envelope: {@code {"error": {"message", "type", "param", "code"}}}.
 * Used for every error the gateway returns, and to read error bodies from OpenAI-compatible providers.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApiError(Body error) {

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Body(String message, String type, String param, String code) {
    }

    public static ApiError of(String message, String type, String code) {
        return new ApiError(new Body(message, type, null, code));
    }
}
