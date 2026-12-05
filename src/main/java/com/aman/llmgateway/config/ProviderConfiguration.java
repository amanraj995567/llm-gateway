package com.aman.llmgateway.config;

import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.openai.OpenAiCompatibleAdapter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Wires the provider adapters. Phase 1 has a single provider, {@code openai}.
 * Phase 2 adds Anthropic and Gemini adapters and a router that chooses between them.
 */
@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class ProviderConfiguration {

    static final String OPENAI = "openai";

    @Bean
    ProviderAdapter openAiAdapter(GatewayProperties properties, RestClient.Builder restClientBuilder) {
        ProviderProperties openai = properties.providers().get(OPENAI);
        if (openai == null) {
            throw new IllegalStateException("Missing config: gateway.providers." + OPENAI);
        }
        // clone(): the auto-configured builder is shared, so each adapter customizes its own copy.
        return new OpenAiCompatibleAdapter(OPENAI, openai, restClientBuilder.clone());
    }
}
