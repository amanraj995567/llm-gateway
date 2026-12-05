package com.aman.llmgateway.provider;

/**
 * A provider call that failed. {@link Kind} classifies the failure so callers can decide what to do
 * (in phase 2 the fallback executor uses it to choose between retry, fallback, or returning the error).
 */
public class ProviderException extends RuntimeException {

    public enum Kind {
        /** Provider rejected the request itself (400/404/422). Caller's fault; another provider won't help. */
        BAD_REQUEST,
        /** Provider rejected our credentials (401/403). Gateway misconfiguration. */
        AUTH,
        /** Provider is rate-limiting us (429). */
        RATE_LIMITED,
        /** Provider returned 5xx. */
        SERVER_ERROR,
        /** Provider accepted the connection but didn't answer within the read timeout. */
        TIMEOUT,
        /** Could not connect (DNS failure, refused, connect timeout). */
        CONNECTION,
        /** Provider answered 2xx but the body was not usable. */
        INVALID_RESPONSE
    }

    private final String provider;
    private final Kind kind;
    private final Integer upstreamStatus;
    private final String retryAfter;

    public ProviderException(String provider, Kind kind, Integer upstreamStatus, String message,
                             String retryAfter, Throwable cause) {
        super(message, cause);
        this.provider = provider;
        this.kind = kind;
        this.upstreamStatus = upstreamStatus;
        this.retryAfter = retryAfter;
    }

    public String provider() {
        return provider;
    }

    public Kind kind() {
        return kind;
    }

    /** HTTP status the provider returned, or {@code null} if there was no HTTP response. */
    public Integer upstreamStatus() {
        return upstreamStatus;
    }

    /** The provider's {@code Retry-After} header, if it sent one. */
    public String retryAfter() {
        return retryAfter;
    }
}
