package com.aman.llmgateway.routing;

/** The requested model is neither a configured alias nor a usable {@code provider/model} pair. */
public class UnknownModelException extends RuntimeException {

    private final String model;

    public UnknownModelException(String model, String message) {
        super(message);
        this.model = model;
    }

    public String model() {
        return model;
    }
}
