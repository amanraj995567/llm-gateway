package com.aman.llmgateway.api;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.execution.FallbackExecutor.ChatResult;
import com.aman.llmgateway.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** OpenAI-compatible chat endpoint. Point any OpenAI SDK's {@code base_url} at {@code http://host:8080/v1}. */
@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    /** Which provider actually served the response. */
    public static final String PROVIDER_HEADER = "x-gateway-provider";

    /** Which of that provider's models was used (the alias stays in the body's {@code model} field). */
    public static final String MODEL_HEADER = "x-gateway-model";

    /** How many providers were tried, so a client can see when a fallback happened. */
    public static final String ATTEMPTS_HEADER = "x-gateway-attempts";

    private final ChatService chatService;

    public ChatCompletionController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping("/chat/completions")
    public ResponseEntity<ChatCompletionResponse> createChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request) {
        if (Boolean.TRUE.equals(request.stream())) {
            throw new UnsupportedFeatureException("stream", "Streaming (stream=true) is not supported yet.");
        }
        ChatResult result = chatService.complete(request);
        return ResponseEntity.ok()
                .header(PROVIDER_HEADER, result.provider())
                .header(MODEL_HEADER, result.model())
                .header(ATTEMPTS_HEADER, String.valueOf(result.providersTried()))
                .body(result.response());
    }
}
