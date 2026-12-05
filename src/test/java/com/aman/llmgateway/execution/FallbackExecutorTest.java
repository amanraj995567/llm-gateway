package com.aman.llmgateway.execution;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.api.dto.ChatMessage;
import com.aman.llmgateway.config.GatewayProperties.CircuitBreakerProperties;
import com.aman.llmgateway.config.GatewayProperties.RetryProperties;
import com.aman.llmgateway.config.ResilienceConfiguration;
import com.aman.llmgateway.execution.AttemptFailure.Reason;
import com.aman.llmgateway.execution.FallbackExecutor.ChatResult;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderException.Kind;
import com.aman.llmgateway.provider.ProviderRegistry;
import com.aman.llmgateway.routing.RouteTarget;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * The fallback chain against stub providers, with the real retry and circuit-breaker policy,
 * so each rule (what is retried, what falls back, when a breaker opens, the time budget) is
 * checked without HTTP.
 */
class FallbackExecutorTest {

    private static final ChatCompletionRequest REQUEST = new ChatCompletionRequest("fast",
            List.of(ChatMessage.assistant("hi")), null, null, null, null, null, null, null, null, null, null, null);

    /** Breaker opens once 4 calls are recorded with at least half failing, and stays open. */
    private static final CircuitBreakerProperties BREAKER =
            new CircuitBreakerProperties(50, 4, 4, Duration.ofMinutes(1), 1);

    /** 2 attempts per provider, with a short backoff to keep the tests fast. */
    private static final RetryProperties RETRY = new RetryProperties(2, Duration.ofMillis(5), 1.0, 0.0);

    private final StubProvider a = new StubProvider("a");
    private final StubProvider b = new StubProvider("b");
    private final CircuitBreakerRegistry breakers =
            CircuitBreakerRegistry.of(ResilienceConfiguration.circuitBreakerConfig(BREAKER));

    private ChatResult run(Duration budget, RetryProperties retry) {
        var executor = new FallbackExecutor(new ProviderRegistry(List.of(a, b)), breakers,
                RetryRegistry.of(ResilienceConfiguration.retryConfig(retry)), budget);
        return executor.execute(List.of(new RouteTarget("a", "m1"), new RouteTarget("b", "m2")), REQUEST);
    }

    private ChatResult run(Duration budget) {
        return run(budget, RETRY);
    }

    private ChatResult run() {
        return run(Duration.ofSeconds(30));
    }

    @Test
    void firstProviderAnswers() {
        a.alwaysAnswer();

        ChatResult result = run();

        assertThat(result.provider()).isEqualTo("a");
        assertThat(result.model()).isEqualTo("m1");
        assertThat(result.providersTried()).isEqualTo(1);
        assertThat(b.calls()).isZero();
    }

    @Test
    void transientErrorIsRetriedOnTheSameProvider() {
        a.then(() -> { throw error("a", Kind.SERVER_ERROR); }).alwaysAnswer();

        ChatResult result = run();

        assertThat(result.provider()).isEqualTo("a");
        assertThat(a.calls()).isEqualTo(2);
        assertThat(b.calls()).isZero();
    }

    @Test
    void persistentServerErrorFallsBackAfterOneRetry() {
        a.alwaysFail(Kind.SERVER_ERROR);
        b.alwaysAnswer();

        ChatResult result = run();

        assertThat(result.provider()).isEqualTo("b");
        assertThat(result.providersTried()).isEqualTo(2);
        assertThat(a.calls()).isEqualTo(2);
    }

    @Test
    void rateLimitFallsBackWithoutRetrying() {
        a.alwaysFail(Kind.RATE_LIMITED);
        b.alwaysAnswer();

        ChatResult result = run();

        assertThat(result.provider()).isEqualTo("b");
        assertThat(a.calls()).isEqualTo(1);
    }

    @Test
    void authFailureFallsBackWithoutRetrying() {
        a.alwaysFail(Kind.AUTH);
        b.alwaysAnswer();

        assertThat(run().provider()).isEqualTo("b");
        assertThat(a.calls()).isEqualTo(1);
    }

    @Test
    void badRequestGoesBackToTheCallerWithoutFallback() {
        a.alwaysFail(Kind.BAD_REQUEST);
        b.alwaysAnswer();

        assertThatThrownBy(this::run)
                .isInstanceOf(ProviderException.class)
                .extracting(e -> ((ProviderException) e).kind()).isEqualTo(Kind.BAD_REQUEST);
        assertThat(a.calls()).isEqualTo(1);
        assertThat(b.calls()).isZero();
    }

    @Test
    void badRequestDoesNotCountAgainstTheProvider() {
        a.alwaysFail(Kind.BAD_REQUEST);

        for (int i = 0; i < 6; i++) {
            assertThatThrownBy(this::run).isInstanceOf(ProviderException.class);
        }
        assertThat(breakers.circuitBreaker("a").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void openCircuitSkipsTheProviderWithoutCallingIt() {
        a.alwaysFail(Kind.SERVER_ERROR);
        b.alwaysAnswer();

        // Two requests, two attempts each: 4 failures recorded, which opens a's breaker.
        run();
        run();
        assertThat(breakers.circuitBreaker("a").getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsBefore = a.calls();

        ChatResult result = run();

        assertThat(result.provider()).isEqualTo("b");
        assertThat(result.providersTried()).isEqualTo(2);
        assertThat(a.calls()).isEqualTo(callsBefore);
    }

    @Test
    void allProvidersFailingReportsEachAttempt() {
        a.alwaysFail(Kind.SERVER_ERROR);
        b.alwaysFail(Kind.RATE_LIMITED);

        AllProvidersFailedException e = catchThrowableOfType(AllProvidersFailedException.class, this::run);

        assertThat(e.failures()).extracting(f -> f.target().provider()).containsExactly("a", "b");
        assertThat(e.failures()).extracting(f -> f.error().kind())
                .containsExactly(Kind.SERVER_ERROR, Kind.RATE_LIMITED);
    }

    @Test
    void slowCallIsCutShortAtTheDeadlineAndEndsTheChain() {
        a.alwaysAnswerAfter(Duration.ofSeconds(5));
        b.alwaysAnswer();

        long start = System.nanoTime();
        AllProvidersFailedException e = catchThrowableOfType(AllProvidersFailedException.class,
                () -> run(Duration.ofMillis(200)));
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).isLessThan(Duration.ofSeconds(2));
        assertThat(e.failures()).extracting(AttemptFailure::reason).containsExactly(Reason.DEADLINE_EXCEEDED);
        assertThat(b.calls()).isZero();
        // Cutting the call short was the gateway's decision, so the provider isn't blamed for it.
        assertThat(breakers.circuitBreaker("a").getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    void deadlineIsCheckedBeforeEachRetry() {
        // The attempt fails well inside the budget, but the retry's backoff outlasts what is left.
        a.alwaysFail(Kind.SERVER_ERROR);
        b.alwaysAnswer();
        var slowBackoff = new RetryProperties(2, Duration.ofMillis(300), 1.0, 0.0);

        AllProvidersFailedException e = catchThrowableOfType(AllProvidersFailedException.class,
                () -> run(Duration.ofMillis(200), slowBackoff));

        assertThat(a.calls()).isEqualTo(1);
        assertThat(b.calls()).isZero();
        assertThat(e.failures()).extracting(AttemptFailure::reason).containsExactly(Reason.DEADLINE_EXCEEDED);
    }

    private static ProviderException error(String provider, Kind kind) {
        return new ProviderException(provider, kind, null, provider + " failed with " + kind, null, null);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /** A provider whose answers are scripted call by call. */
    private static final class StubProvider implements ProviderAdapter {

        private final String name;
        private final Deque<Supplier<ChatCompletionResponse>> script = new ArrayDeque<>();
        private Supplier<ChatCompletionResponse> standing;
        private final AtomicInteger calls = new AtomicInteger();

        StubProvider(String name) {
            this.name = name;
            this.standing = () -> { throw new IllegalStateException(name + " was not expected to be called"); };
        }

        StubProvider then(Supplier<ChatCompletionResponse> next) {
            script.add(next);
            return this;
        }

        void alwaysAnswer() {
            standing = this::answer;
        }

        void alwaysAnswerAfter(Duration delay) {
            standing = () -> {
                sleep(delay);
                return answer();
            };
        }

        void alwaysFail(Kind kind) {
            standing = () -> { throw error(name, kind); };
        }

        int calls() {
            return calls.get();
        }

        private ChatCompletionResponse answer() {
            return ChatCompletionResponse.of("id-" + name, name + "-model", "hi from " + name, "stop", 1, 1);
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public ChatCompletionResponse chat(ChatCompletionRequest request, String model) {
            calls.incrementAndGet();
            Supplier<ChatCompletionResponse> next = script.poll();
            return (next != null ? next : standing).get();
        }

        @Override
        public Duration maxCallDuration() {
            return Duration.ofSeconds(60);
        }
    }
}
