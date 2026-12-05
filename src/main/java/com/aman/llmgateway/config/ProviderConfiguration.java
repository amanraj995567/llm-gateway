package com.aman.llmgateway.config;

import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.execution.FallbackExecutor;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderRegistry;
import com.aman.llmgateway.provider.anthropic.AnthropicAdapter;
import com.aman.llmgateway.provider.gemini.GeminiAdapter;
import com.aman.llmgateway.provider.openai.OpenAiCompatibleAdapter;
import com.aman.llmgateway.routing.Router;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/** Builds one adapter per configured provider, then the router and executor that use them. */
@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class ProviderConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ProviderConfiguration.class);

    @Bean
    ProviderRegistry providerRegistry(GatewayProperties properties, RestClient.Builder restClientBuilder) {
        List<ProviderAdapter> adapters = properties.providers().entrySet().stream()
                .filter(entry -> isEnabled(entry.getKey(), entry.getValue()))
                .map(entry -> createAdapter(entry.getKey(), entry.getValue(), restClientBuilder))
                .toList();
        if (adapters.isEmpty()) {
            throw new IllegalStateException("No enabled providers under gateway.providers");
        }
        log.info("Enabled providers: {}", adapters.stream().map(ProviderAdapter::name).toList());
        return new ProviderRegistry(adapters);
    }

    private boolean isEnabled(String name, ProviderProperties properties) {
        if (!properties.enabled()) {
            log.info("Provider '{}' is disabled by configuration", name);
        }
        return properties.enabled();
    }

    private ProviderAdapter createAdapter(String name, ProviderProperties properties,
                                          RestClient.Builder restClientBuilder) {
        // clone(): the auto-configured builder is shared, so each adapter customizes its own copy.
        RestClient.Builder builder = restClientBuilder.clone();
        return switch (properties.type()) {
            case OPENAI -> new OpenAiCompatibleAdapter(name, properties, builder);
            case ANTHROPIC -> new AnthropicAdapter(name, properties, builder);
            case GEMINI -> new GeminiAdapter(name, properties, builder);
        };
    }

    @Bean
    Router router(GatewayProperties properties, ProviderRegistry registry) {
        Map<String, List<String>> routes = properties.routes() == null ? Map.of() : properties.routes();
        return new Router(routes, properties.defaultProvider(), registry);
    }

    @Bean
    FallbackExecutor fallbackExecutor(ProviderRegistry registry, CircuitBreakerRegistry circuitBreakers,
                                      RetryRegistry retries, GatewayProperties properties) {
        return new FallbackExecutor(registry, circuitBreakers, retries, properties.requestDeadline());
    }
}
