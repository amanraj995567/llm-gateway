package com.aman.llmgateway.api;

import com.aman.llmgateway.api.dto.ApiError;
import com.aman.llmgateway.provider.ProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * Turns every error into OpenAI's error format, so OpenAI SDKs raise their usual typed exceptions
 * (BadRequestError, InternalServerError, ...), which they choose from the HTTP status.
 */
@RestControllerAdvice
public class GatewayExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayExceptionHandler.class);

    private static final String INVALID_REQUEST = "invalid_request_error";
    private static final String API_ERROR = "api_error";

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        FieldError first = e.getBindingResult().getFieldError();
        var body = new ApiError(new ApiError.Body("Invalid request: " + message, INVALID_REQUEST,
                first == null ? null : first.getField(), null));
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("Request body is missing or is not valid JSON for this endpoint.",
                        INVALID_REQUEST, null));
    }

    @ExceptionHandler(UnsupportedFeatureException.class)
    ResponseEntity<ApiError> handleUnsupported(UnsupportedFeatureException e) {
        var body = new ApiError(new ApiError.Body(e.getMessage(), INVALID_REQUEST, e.param(), "unsupported_feature"));
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler(ProviderException.class)
    ResponseEntity<ApiError> handleProvider(ProviderException e) {
        String provider = e.provider();
        ResponseEntity.BodyBuilder response;
        ApiError body;
        switch (e.kind()) {
            case BAD_REQUEST -> {
                // The provider rejected the request content (bad param, unknown model, context too long).
                // That's the caller's problem, so pass the status and the provider's message through.
                int status = e.upstreamStatus() != null ? e.upstreamStatus() : 400;
                response = ResponseEntity.status(status);
                body = ApiError.of(e.getMessage(), INVALID_REQUEST, "provider_rejected_request");
            }
            case AUTH -> {
                // Our provider key is wrong. Don't echo the provider's message: it can include part of the key.
                response = ResponseEntity.status(HttpStatus.BAD_GATEWAY);
                body = ApiError.of("Gateway could not authenticate with provider '" + provider + "'.",
                        API_ERROR, "provider_auth_failed");
            }
            case RATE_LIMITED -> {
                // 503, not 429: 429 is reserved for the gateway's own per-key limits (phase 5).
                response = ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE);
                if (e.retryAfter() != null) {
                    response.header(HttpHeaders.RETRY_AFTER, e.retryAfter());
                }
                body = ApiError.of("Provider '" + provider + "' is rate limiting the gateway. Try again later.",
                        API_ERROR, "provider_rate_limited");
            }
            case TIMEOUT -> {
                response = ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT);
                body = ApiError.of(e.getMessage(), API_ERROR, "provider_timeout");
            }
            case CONNECTION -> {
                response = ResponseEntity.status(HttpStatus.BAD_GATEWAY);
                body = ApiError.of(e.getMessage(), API_ERROR, "provider_unavailable");
            }
            case SERVER_ERROR, INVALID_RESPONSE -> {
                response = ResponseEntity.status(HttpStatus.BAD_GATEWAY);
                body = ApiError.of("Provider '" + provider + "' failed: " + e.getMessage(), API_ERROR, "provider_error");
            }
            default -> throw new IllegalStateException("Unhandled kind " + e.kind());
        }
        return response.header(ChatCompletionController.PROVIDER_HEADER, provider).body(body);
    }

    /** Spring MVC's own errors (404, 405, 415, ...) keep their status; anything else is a 500. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleOther(Exception e) {
        if (e instanceof ErrorResponse springError) {
            HttpStatusCode status = springError.getStatusCode();
            String detail = springError.getBody().getDetail();
            String type = status.is4xxClientError() ? INVALID_REQUEST : API_ERROR;
            return ResponseEntity.status(status)
                    .body(ApiError.of(detail != null ? detail : e.getMessage(), type, null));
        }
        log.error("Unhandled error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiError.of("Internal gateway error.", "server_error", null));
    }
}
