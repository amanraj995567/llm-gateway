package com.aman.llmgateway.execution;

import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderException.Kind;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The policy table: for each kind of failure, retry? count against the provider? fall back? */
class FailureHandlingTest {

    @ParameterizedTest(name = "{0}: retry={1} countsAgainstProvider={2} fallback={3}")
    @CsvSource({
            "SERVER_ERROR,     true,  true,  true",
            "TIMEOUT,          true,  true,  true",
            "CONNECTION,       true,  true,  true",
            "INVALID_RESPONSE, true,  true,  true",
            "RATE_LIMITED,     false, true,  true",
            "AUTH,             false, true,  true",
            "BAD_REQUEST,      false, false, false",
    })
    void policy(Kind kind, boolean retry, boolean countsAgainstProvider, boolean fallback) {
        ProviderException e = new ProviderException("p", kind, null, "msg", null, null);

        assertThat(FailureHandling.isRetryable(e)).isEqualTo(retry);
        assertThat(FailureHandling.countsAgainstProvider(e)).isEqualTo(countsAgainstProvider);
        assertThat(FailureHandling.shouldFallback(e)).isEqualTo(fallback);
    }

    @ParameterizedTest
    @CsvSource({"true", "false"})
    void gatewayOwnErrorsAreNeitherRetriedNorHeldAgainstTheProvider(boolean deadline) {
        RuntimeException e = deadline ? new DeadlineExceededException() : new IllegalStateException("bug");

        assertThat(FailureHandling.isRetryable(e)).isFalse();
        assertThat(FailureHandling.countsAgainstProvider(e)).isFalse();
    }
}
