package com.aman.llmgateway.execution;

import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderException.Kind;

import java.util.EnumSet;
import java.util.Set;

/**
 * The policy behind every retry, fallback and circuit-breaker decision, in one place.
 *
 * <p>The three questions are deliberately separate, because the answers differ.
 * A 429, for example, is not worth retrying (it would just be refused again), but it is worth
 * falling back from, and it should count against the provider's health.
 */
public final class FailureHandling {

    /** Failures that may pass on their own, so one quick retry against the same provider is worth it. */
    private static final Set<Kind> RETRYABLE =
            EnumSet.of(Kind.SERVER_ERROR, Kind.TIMEOUT, Kind.CONNECTION, Kind.INVALID_RESPONSE);

    /** Failures that say something is wrong with the provider, not with the request. */
    private static final Set<Kind> PROVIDER_FAULT =
            EnumSet.of(Kind.SERVER_ERROR, Kind.TIMEOUT, Kind.CONNECTION, Kind.INVALID_RESPONSE,
                    Kind.RATE_LIMITED, Kind.AUTH);

    private FailureHandling() {
    }

    /**
     * Should the same provider be tried again?
     * Never for 429: retrying a rate limit wastes the time budget and adds load to a provider
     * that has already said no. Never for 4xx: the request itself is the problem.
     */
    public static boolean isRetryable(Throwable t) {
        return t instanceof ProviderException e && RETRYABLE.contains(e.kind());
    }

    /**
     * Should this failure count toward opening the provider's circuit breaker?
     * A request the provider rejected as invalid says nothing about its health, so it does not.
     */
    public static boolean countsAgainstProvider(Throwable t) {
        return t instanceof ProviderException e && PROVIDER_FAULT.contains(e.kind());
    }

    /**
     * Should the next provider in the chain be tried?
     * Not for {@link Kind#BAD_REQUEST}: the caller sent something invalid (unknown model,
     * context too long), and every other provider would reject it too, so the error goes back
     * to the caller instead of burning the whole chain.
     */
    public static boolean shouldFallback(ProviderException e) {
        return e.kind() != Kind.BAD_REQUEST;
    }
}
