package com.aman.llmgateway.service;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.execution.FallbackExecutor;
import com.aman.llmgateway.execution.FallbackExecutor.ChatResult;
import com.aman.llmgateway.routing.RouteTarget;
import com.aman.llmgateway.routing.Router;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * The request path for a chat completion: resolve the model to a chain of providers,
 * then run that chain until one answers.
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final Router router;
    private final FallbackExecutor executor;

    public ChatService(Router router, FallbackExecutor executor) {
        this.router = router;
        this.executor = executor;
    }

    public ChatResult complete(ChatCompletionRequest request) {
        List<RouteTarget> chain = router.chainFor(request.model());
        log.debug("Routing model '{}' to chain {}", request.model(), chain);

        ChatResult result = executor.execute(chain, request);
        var usage = result.response().usage();
        log.info("chat ok alias={} provider={} model={} providersTried={} latencyMs={} "
                        + "promptTokens={} completionTokens={}",
                request.model(), result.provider(), result.model(), result.providersTried(),
                result.latencyMs(),
                usage == null ? null : usage.promptTokens(),
                usage == null ? null : usage.completionTokens());
        return result;
    }
}
