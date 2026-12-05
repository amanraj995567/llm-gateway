package com.aman.llmgateway.api;

/** The request uses an OpenAI feature the gateway doesn't support yet. Returned as a 400. */
public class UnsupportedFeatureException extends RuntimeException {

    private final String param;

    public UnsupportedFeatureException(String param, String message) {
        super(message);
        this.param = param;
    }

    public String param() {
        return param;
    }
}
