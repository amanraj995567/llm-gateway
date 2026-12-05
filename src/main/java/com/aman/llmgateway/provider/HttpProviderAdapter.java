package com.aman.llmgateway.provider;

import com.aman.llmgateway.config.GatewayProperties.ProviderProperties;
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
import java.time.Duration;
import java.util.Optional;

/**
 * Shared plumbing for adapters that call a provider over HTTP: a dedicated client per provider,
 * and one place where every transport failure becomes a classified {@link ProviderException}.
 * Subclasses only deal with translating the request and the response.
 */
public abstract class HttpProviderAdapter implements ProviderAdapter {

    private final String name;
    protected final ProviderProperties properties;
    protected final RestClient restClient;

    protected HttpProviderAdapter(String name, ProviderProperties properties, RestClient.Builder builder) {
        this.name = name;
        this.properties = properties;
        // A dedicated HTTP client (and connection pool) per provider, so a slow provider
        // can't exhaust connections that other providers need.
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        // The read timeout is the per-attempt time limit: a provider that goes quiet
        // fails here instead of holding the request until the caller gives up.
        requestFactory.setReadTimeout(properties.readTimeout());

        builder.baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
        authenticate(builder, properties);
        this.restClient = builder.build();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Duration maxCallDuration() {
        return properties.connectTimeout().plus(properties.readTimeout());
    }

    /** Adds this provider's credentials and any required protocol headers to the client. */
    protected abstract void authenticate(RestClient.Builder builder, ProviderProperties properties);

    /** Pulls a human-readable message out of this provider's error body, if it has one. */
    protected Optional<String> upstreamMessage(RestClientResponseException e) {
        return Optional.empty();
    }

    /** POSTs {@code body} to {@code uri} and reads the response, mapping every failure to a {@link ProviderException}. */
    protected <T> T post(String uri, Object body, Class<T> responseType) {
        try {
            T response = restClient.post()
                    .uri(uri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(responseType);
            if (response == null) {
                throw invalidResponse("returned an empty body", null);
            }
            return response;
        } catch (RestClientResponseException e) {
            throw fromHttpError(e);
        } catch (ResourceAccessException e) {
            throw fromIoError(e);
        } catch (RestClientException e) {
            throw invalidResponse("returned a response the gateway could not read", e);
        }
    }

    protected ProviderException invalidResponse(String what, Throwable cause) {
        return new ProviderException(name, Kind.INVALID_RESPONSE, null,
                "Provider '" + name + "' " + what, null, cause);
    }

    private ProviderException fromHttpError(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        Kind kind = switch (status) {
            case 401, 403 -> Kind.AUTH;
            case 429 -> Kind.RATE_LIMITED;
            default -> status >= 500 ? Kind.SERVER_ERROR : Kind.BAD_REQUEST;
        };
        String message = safeUpstreamMessage(e)
                .orElseGet(() -> "Provider '" + name + "' returned HTTP " + status);
        String retryAfter = e.getResponseHeaders() == null ? null
                : e.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER);
        return new ProviderException(name, kind, status, message, retryAfter, e);
    }

    private Optional<String> safeUpstreamMessage(RestClientResponseException e) {
        try {
            return upstreamMessage(e).filter(message -> !message.isBlank());
        } catch (RuntimeException ignored) {
            // Error body wasn't the shape we expected. A generic message is fine.
            return Optional.empty();
        }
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
