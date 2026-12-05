package com.aman.llmgateway.config;

import com.aman.llmgateway.config.GatewayProperties.CircuitBreakerProperties;
import com.aman.llmgateway.config.GatewayProperties.RetryProperties;
import com.aman.llmgateway.execution.DeadlineExceededException;
import com.aman.llmgateway.execution.FailureHandling;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Retry and circuit-breaker registries. Both hand out one instance per provider name, created
 * on first use, so each provider fails (and recovers) independently of the others.
 */
@Configuration
public class ResilienceConfiguration {

    @Bean
    CircuitBreakerRegistry circuitBreakerRegistry(GatewayProperties properties) {
        return CircuitBreakerRegistry.of(circuitBreakerConfig(properties.resilience().circuitBreaker()));
    }

    @Bean
    RetryRegistry retryRegistry(GatewayProperties properties) {
        return RetryRegistry.of(retryConfig(properties.resilience().retry()));
    }

    /** Public so tests exercise the real policy rather than a copy of it. */
    public static CircuitBreakerConfig circuitBreakerConfig(CircuitBreakerProperties cb) {
        return CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(cb.slidingWindowSize())
                .minimumNumberOfCalls(cb.minimumNumberOfCalls())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(cb.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(cb.permittedCallsInHalfOpen())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(FailureHandling::countsAgainstProvider)
                // The gateway cutting a call short for its own budget says nothing about the
                // provider's health, so it counts as neither a failure nor a success.
                .ignoreExceptions(DeadlineExceededException.class)
                .build();
    }

    public static RetryConfig retryConfig(RetryProperties retry) {
        return RetryConfig.custom()
                .maxAttempts(retry.maxAttempts())
                // Exponential backoff with jitter, so retries from many instances don't
                // hit a recovering provider in lockstep.
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        retry.initialBackoff(), retry.backoffMultiplier(), retry.randomizedWait()))
                .retryOnException(FailureHandling::isRetryable)
                .build();
    }
}
