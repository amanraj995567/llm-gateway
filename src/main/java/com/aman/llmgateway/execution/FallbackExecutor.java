package com.aman.llmgateway.execution;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderRegistry;
import com.aman.llmgateway.routing.RouteTarget;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Walks a fallback chain until one provider answers.
 *
 * <p>Per provider the call is wrapped as <b>retry(circuit breaker(deadline(call)))</b>:
 * the breaker sees every attempt, and once it opens, the retry loop stops immediately because a
 * rejected call is not retryable. Each attempt is limited by the provider's HTTP timeouts or by the
 * time the request has left, whichever ends first ({@link RequestDeadline}), and running out of
 * budget ends the whole chain, since every later attempt would have no time either.
 *
 * <p>What counts as retryable, as a provider's fault, or as worth falling back from is decided
 * in one place: {@link FailureHandling}.
 */
public class FallbackExecutor {

    private static final Logger log = LoggerFactory.getLogger(FallbackExecutor.class);

    private final ProviderRegistry providers;
    private final CircuitBreakerRegistry circuitBreakers;
    private final RetryRegistry retries;
    private final Duration requestBudget;

    public FallbackExecutor(ProviderRegistry providers, CircuitBreakerRegistry circuitBreakers,
                            RetryRegistry retries, Duration requestBudget) {
        this.providers = providers;
        this.circuitBreakers = circuitBreakers;
        this.retries = retries;
        this.requestBudget = requestBudget;
    }

    /**
     * @throws ProviderException            if a provider rejected the request itself (no point falling back)
     * @throws AllProvidersFailedException  if the chain ran out without an answer
     */
    public ChatResult execute(List<RouteTarget> chain, ChatCompletionRequest request) {
        RequestDeadline deadline = new RequestDeadline(requestBudget);
        List<AttemptFailure> failures = new ArrayList<>();

        for (RouteTarget target : chain) {
            if (!deadline.hasTimeLeft()) {
                failures.add(AttemptFailure.deadlineExceeded(target));
                break;
            }
            try {
                ChatCompletionResponse response = callWithResilience(target, request, deadline);
                return new ChatResult(target, response, failures.size() + 1, deadline.elapsedMillis());
            } catch (DeadlineExceededException e) {
                log.warn("Request budget of {} ran out while calling {}", requestBudget, target);
                failures.add(AttemptFailure.deadlineExceeded(target));
                break;
            } catch (CallNotPermittedException e) {
                // The breaker is open: this provider is known to be failing, so it costs ~0ms to skip.
                log.warn("Skipping {}: circuit is open", target);
                failures.add(AttemptFailure.circuitOpen(target));
            } catch (ProviderException e) {
                if (!FailureHandling.shouldFallback(e)) {
                    throw e;
                }
                log.warn("Provider {} failed ({}), falling back: {}", target, e.kind(), e.getMessage());
                failures.add(AttemptFailure.of(target, e));
            }
        }
        throw new AllProvidersFailedException(failures);
    }

    private ChatCompletionResponse callWithResilience(RouteTarget target, ChatCompletionRequest request,
                                                     RequestDeadline deadline) {
        ProviderAdapter adapter = providers.get(target.provider());
        CircuitBreaker breaker = circuitBreakers.circuitBreaker(target.provider());
        Retry retry = retries.retry(target.provider());

        // The deadline is innermost, so it is checked again before every retry,
        // including after the retry's backoff wait.
        Supplier<ChatCompletionResponse> call = () ->
                deadline.run(() -> adapter.chat(request, target.model()), adapter.maxCallDuration());
        return Retry.decorateSupplier(retry, CircuitBreaker.decorateSupplier(breaker, call)).get();
    }

    /** A completion, plus which provider produced it and how many were tried to get it. */
    public record ChatResult(RouteTarget target, ChatCompletionResponse response,
                             int providersTried, long latencyMs) {

        public String provider() {
            return target.provider();
        }

        public String model() {
            return target.model();
        }
    }
}
