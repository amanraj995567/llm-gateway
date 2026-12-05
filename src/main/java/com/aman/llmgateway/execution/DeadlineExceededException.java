package com.aman.llmgateway.execution;

/**
 * The request's time budget ran out, either before an attempt could start or during one.
 *
 * <p>Deliberately not a {@link com.aman.llmgateway.provider.ProviderException}: running out of
 * budget is the gateway's decision, not the provider's fault, so it is never retried and the
 * circuit breaker ignores it.
 */
public class DeadlineExceededException extends RuntimeException {

    public DeadlineExceededException() {
        super("No time left in the request budget", null, false, false);
    }
}
