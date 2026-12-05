package com.aman.llmgateway.routing;

/**
 * One link in a fallback chain: the provider to call and the model to ask it for.
 * Written as {@code "provider/model"} in configuration, e.g. {@code openai/gpt-4o-mini}.
 */
public record RouteTarget(String provider, String model) {

    public static RouteTarget parse(String entry) {
        int slash = entry.indexOf('/');
        if (slash <= 0 || slash == entry.length() - 1) {
            throw new IllegalArgumentException(
                    "Route entry must look like 'provider/model' but was '" + entry + "'");
        }
        return new RouteTarget(entry.substring(0, slash), entry.substring(slash + 1));
    }

    @Override
    public String toString() {
        return provider + "/" + model;
    }
}
