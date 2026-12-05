package com.aman.llmgateway.api;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.service.ChatService;
import com.aman.llmgateway.service.ChatService.ChatResult;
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

    public static final String PROVIDER_HEADER = "x-gateway-provider";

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
                .body(result.response());
    }
}
