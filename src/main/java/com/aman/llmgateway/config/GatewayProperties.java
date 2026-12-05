package com.aman.llmgateway.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.Map;

/** Everything under {@code gateway.*} in application.yaml. */
@Validated
@ConfigurationProperties("gateway")
public record GatewayProperties(@NotEmpty Map<String, @Valid ProviderProperties> providers) {

    public record ProviderProperties(
            @NotBlank String baseUrl,
            String apiKey,
            @NotNull @DefaultValue("2s") Duration connectTimeout,
            @NotNull @DefaultValue("60s") Duration readTimeout) {
    }
}
