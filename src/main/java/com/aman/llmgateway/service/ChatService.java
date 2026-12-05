package com.aman.llmgateway.service;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs a chat completion against a provider.
 * Phase 1: always the single configured provider. Phase 2 replaces this with routing + fallback.
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final ProviderAdapter provider;

    public ChatService(ProviderAdapter provider) {
        this.provider = provider;
    }

    public ChatResult complete(ChatCompletionRequest request) {
        long start = System.nanoTime();
        try {
            ChatCompletionResponse response = provider.chat(request);
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            var usage = response.usage();
            log.info("chat ok provider={} model={} latencyMs={} promptTokens={} completionTokens={}",
                    provider.name(), response.model(), latencyMs,
                    usage == null ? null : usage.promptTokens(),
                    usage == null ? null : usage.completionTokens());
            return new ChatResult(provider.name(), response, latencyMs);
        } catch (ProviderException e) {
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            log.warn("chat failed provider={} model={} latencyMs={} kind={} upstreamStatus={} message={}",
                    e.provider(), request.model(), latencyMs, e.kind(), e.upstreamStatus(), e.getMessage());
            throw e;
        }
    }

    /** A successful completion plus which provider served it. */
    public record ChatResult(String provider, ChatCompletionResponse response, long latencyMs) {
    }
}
