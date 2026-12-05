package com.aman.llmgateway.execution;

import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderException.Kind;
import com.aman.llmgateway.routing.RouteTarget;

/**
 * Why one link of the chain didn't produce an answer.
 * Collected for every attempt so a failed request can report what each provider did, and so the
 * error handler can pick a status that reflects what actually went wrong.
 *
 * @param error the provider's error, present only when {@code reason} is {@link Reason#PROVIDER_ERROR}
 */
public record AttemptFailure(RouteTarget target, Reason reason, ProviderException error) {

    public enum Reason {
        /** The provider was called and failed. */
        PROVIDER_ERROR,
        /** The provider's circuit breaker was open, so it was skipped without a call. */
        CIRCUIT_OPEN,
        /** The request's time budget ran out before or during this attempt. */
        DEADLINE_EXCEEDED
    }

    public static AttemptFailure of(RouteTarget target, ProviderException e) {
        return new AttemptFailure(target, Reason.PROVIDER_ERROR, e);
    }

    public static AttemptFailure circuitOpen(RouteTarget target) {
        return new AttemptFailure(target, Reason.CIRCUIT_OPEN, null);
    }

    public static AttemptFailure deadlineExceeded(RouteTarget target) {
        return new AttemptFailure(target, Reason.DEADLINE_EXCEEDED, null);
    }

    /** True if this attempt ran out of time, by the provider's timeout or the request's budget. */
    public boolean timedOut() {
        return reason == Reason.DEADLINE_EXCEEDED || (error != null && error.kind() == Kind.TIMEOUT);
    }

    /** The provider's {@code Retry-After} header, if it sent one. */
    public String retryAfter() {
        return error == null ? null : error.retryAfter();
    }

    /** One line for the client-facing error, e.g. {@code openai/gpt-4o-mini: server_error: ...}. */
    public String describe() {
        String what = switch (reason) {
            case CIRCUIT_OPEN -> "circuit_open: provider is failing, so it was skipped";
            case DEADLINE_EXCEEDED -> "deadline_exceeded: no time left in the request budget";
            case PROVIDER_ERROR -> error.kind().name().toLowerCase() + ": " + safeMessage();
        };
        return target + ": " + what;
    }

    /** The provider's message, except for auth errors, whose message can include part of the key. */
    private String safeMessage() {
        return error.kind() == Kind.AUTH
                ? "gateway could not authenticate with this provider"
                : error.getMessage();
    }
}
