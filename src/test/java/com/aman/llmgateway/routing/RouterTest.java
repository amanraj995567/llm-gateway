package com.aman.llmgateway.routing;

import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderRegistry;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RouterTest {

    private static ProviderRegistry enabled(String... names) {
        return new ProviderRegistry(Arrays.stream(names).map(RouterTest::provider).toList());
    }

    private static ProviderAdapter provider(String name) {
        return new ProviderAdapter() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public ChatCompletionResponse chat(ChatCompletionRequest request, String model) {
                throw new UnsupportedOperationException();
            }
        };
    }

    private final Router router = new Router(
            Map.of("fast", List.of("openai/gpt-4o-mini", "anthropic/claude-haiku-4-5")),
            "openai", enabled("openai", "anthropic"));

    @Test
    void aliasResolvesToItsChainInOrder() {
        assertThat(router.chainFor("fast")).containsExactly(
                new RouteTarget("openai", "gpt-4o-mini"),
                new RouteTarget("anthropic", "claude-haiku-4-5"));
    }

    @Test
    void providerSlashModelGoesToThatProviderOnly() {
        assertThat(router.chainFor("anthropic/claude-sonnet-4-5"))
                .containsExactly(new RouteTarget("anthropic", "claude-sonnet-4-5"));
    }

    @Test
    void bareModelGoesToTheDefaultProvider() {
        assertThat(router.chainFor("gpt-4o")).containsExactly(new RouteTarget("openai", "gpt-4o"));
    }

    @Test
    void modelNameMayItselfContainSlashes() {
        assertThat(router.chainFor("openai/meta-llama/llama-3-70b"))
                .containsExactly(new RouteTarget("openai", "meta-llama/llama-3-70b"));
    }

    @Test
    void unknownProviderIsRejected() {
        assertThatThrownBy(() -> router.chainFor("mistral/large"))
                .isInstanceOf(UnknownModelException.class)
                .hasMessageContaining("mistral");
    }

    @Test
    void disabledProvidersAreDroppedFromChains() {
        Router onlyOpenAi = new Router(
                Map.of("fast", List.of("gemini/gemini-2.0-flash", "openai/gpt-4o-mini")),
                "openai", enabled("openai"));

        assertThat(onlyOpenAi.chainFor("fast")).containsExactly(new RouteTarget("openai", "gpt-4o-mini"));
    }

    @Test
    void malformedRouteFailsAtStartup() {
        assertThatThrownBy(() -> new Router(Map.of("bad", List.of("no-slash")), "openai", enabled("openai")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void defaultProviderMustBeEnabled() {
        assertThatThrownBy(() -> new Router(Map.of(), "gemini", enabled("openai")))
                .isInstanceOf(IllegalStateException.class);
    }
}
