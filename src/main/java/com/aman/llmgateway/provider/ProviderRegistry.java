package com.aman.llmgateway.provider;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/** The adapters this gateway can route to, looked up by provider name. */
public class ProviderRegistry {

    private final Map<String, ProviderAdapter> adapters = new LinkedHashMap<>();

    public ProviderRegistry(Collection<ProviderAdapter> adapters) {
        adapters.forEach(adapter -> this.adapters.put(adapter.name(), adapter));
    }

    public boolean contains(String provider) {
        return adapters.containsKey(provider);
    }

    public ProviderAdapter get(String provider) {
        ProviderAdapter adapter = adapters.get(provider);
        if (adapter == null) {
            throw new IllegalArgumentException("No such provider: " + provider);
        }
        return adapter;
    }

    public Collection<String> names() {
        return adapters.keySet();
    }
}
