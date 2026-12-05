package com.aman.llmgateway.provider.openai;

import com.aman.llmgateway.api.dto.ApiError;
import com.aman.llmgateway.api.dto.ChatCompletionRequest;
import com.aman.llmgateway.api.dto.ChatCompletionResponse;
import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
import com.aman.llmgateway.provider.ProviderAdapter;
import com.aman.llmgateway.provider.ProviderException;
import com.aman.llmgateway.provider.ProviderException.Kind;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;

/**
 * Adapter for any provider that speaks the OpenAI Chat Completions API: OpenAI itself, and also
 * Groq, Together, OpenRouter, Ollama, vLLM, etc. (just change {@code base-url}).
 * Since the gateway's own format is OpenAI's, no translation is needed: the request goes upstream as-is.
 */
public class OpenAiCompatibleAdapter implements ProviderAdapter {

    private final String name;
    private final RestClient restClient;

    public OpenAiCompatibleAdapter(String name, ProviderProperties props, RestClient.Builder builder) {
        this.name = name;
        this.restClient = buildClient(props, builder);
    }

    private static RestClient buildClient(ProviderProperties props, RestClient.Builder builder) {
        // A dedicated HTTP client (and connection pool) per provider, so a slow provider
        // can't exhaust connections that other providers need.
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(props.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(props.readTimeout());

        builder.baseUrl(props.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        // Ollama and other self-hosted servers need no key, so only send one if configured.
        if (props.apiKey() != null && !props.apiKey().isBlank()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + props.apiKey());
        }
        return builder.build();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public ChatCompletionResponse chat(ChatCompletionRequest request) {
        ChatCompletionResponse response;
        try {
            response = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request.withoutStream())
                    .retrieve()
                    .body(ChatCompletionResponse.class);
        } catch (RestClientResponseException e) {
            throw fromHttpError(e);
        } catch (ResourceAccessException e) {
            throw fromIoError(e);
        } catch (RestClientException e) {
            throw new ProviderException(name, Kind.INVALID_RESPONSE, null,
                    "Could not read response from provider '" + name + "'", null, e);
        }
        if (response == null || response.choices() == null || response.choices().isEmpty()) {
            throw new ProviderException(name, Kind.INVALID_RESPONSE, 200,
                    "Provider '" + name + "' returned no choices", null, null);
        }
        return response;
    }

    private ProviderException fromHttpError(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        Kind kind = switch (status) {
            case 401, 403 -> Kind.AUTH;
            case 429 -> Kind.RATE_LIMITED;
            default -> status >= 500 ? Kind.SERVER_ERROR : Kind.BAD_REQUEST;
        };
        String retryAfter = e.getResponseHeaders() == null ? null
                : e.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        return new ProviderException(name, kind, status, upstreamMessage(e, status), retryAfter, e);
    }

    /** Pulls {@code error.message} out of an OpenAI-style error body, if there is one. */
    private String upstreamMessage(RestClientResponseException e, int status) {
        try {
            ApiError body = e.getResponseBodyAs(ApiError.class);
            if (body != null && body.error() != null && body.error().message() != null) {
                return body.error().message();
            }
        } catch (RuntimeException ignored) {
            // Not JSON, or not OpenAI's error shape. Fall through to a generic message.
        }
        return "Provider '" + name + "' returned HTTP " + status;
    }

    private ProviderException fromIoError(ResourceAccessException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof HttpConnectTimeoutException) {
                return new ProviderException(name, Kind.CONNECTION, null,
                        "Timed out connecting to provider '" + name + "'", null, e);
            }
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return new ProviderException(name, Kind.TIMEOUT, null,
                        "Provider '" + name + "' did not respond in time", null, e);
            }
        }
        return new ProviderException(name, Kind.CONNECTION, null,
                "Could not reach provider '" + name + "'", null, e);
    }
}
