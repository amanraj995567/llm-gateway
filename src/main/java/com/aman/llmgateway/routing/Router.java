package com.aman.llmgateway.routing;

import com.aman.llmgateway.provider.ProviderRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns the model the client asked for into an ordered chain of providers to try.
 *
 * <p>Three ways a model resolves, in order:
 * <ol>
 *   <li><b>alias</b> ({@code fast}) - the configured fallback chain for that alias</li>
 *   <li><b>provider/model</b> ({@code anthropic/claude-sonnet-4-5}) - that one provider, no fallback</li>
 *   <li><b>bare model name</b> ({@code gpt-4o-mini}) - the default provider, no fallback</li>
 * </ol>
 *
 * <p>Phase 2 keeps chain order exactly as configured (priority routing).
 * Phase 6 reorders it by health, latency and cost.
 */
public class Router {

    private static final Logger log = LoggerFactory.getLogger(Router.class);

    private final Map<String, List<RouteTarget>> chains;
    private final String defaultProvider;
    private final ProviderRegistry providers;

    public Router(Map<String, List<String>> routes, String defaultProvider, ProviderRegistry providers) {
        this.providers = providers;
        this.defaultProvider = defaultProvider;
        this.chains = buildChains(routes, providers);
        if (!providers.contains(defaultProvider)) {
            throw new IllegalStateException("gateway.default-provider '" + defaultProvider
                    + "' is not one of the enabled providers " + providers.names());
        }
        chains.forEach((alias, chain) -> log.info("route {} -> {}", alias, chain));
    }

    /**
     * Resolves aliases once at startup, so a malformed route fails the build rather than a request.
     * Targets naming a provider that is disabled in this environment are dropped with a warning,
     * which is what lets one config file work with only some provider keys present.
     *
     * <p>An alias left with no targets at all is dropped too, rather than failing startup: one
     * unusable alias shouldn't take the gateway down for every other alias. Requests for it get a
     * 404 that lists what is available.
     */
    private static Map<String, List<RouteTarget>> buildChains(Map<String, List<String>> routes,
                                                              ProviderRegistry providers) {
        Map<String, List<RouteTarget>> chains = new LinkedHashMap<>();
        routes.forEach((alias, entries) -> {
            List<RouteTarget> chain = entries.stream()
                    .map(RouteTarget::parse)
                    .filter(target -> {
                        boolean known = providers.contains(target.provider());
                        if (!known) {
                            log.warn("Dropping {} from alias '{}': provider is not enabled", target, alias);
                        }
                        return known;
                    })
                    .toList();
            if (chain.isEmpty()) {
                log.warn("Alias '{}' has no enabled providers and will not be routable", alias);
            } else {
                chains.put(alias, chain);
            }
        });
        return chains;
    }

    public List<RouteTarget> chainFor(String model) {
        List<RouteTarget> alias = chains.get(model);
        if (alias != null) {
            return alias;
        }
        if (model.contains("/")) {
            RouteTarget target = RouteTarget.parse(model);
            if (providers.contains(target.provider())) {
                return List.of(target);
            }
            throw new UnknownModelException(model, "Unknown provider '" + target.provider()
                    + "'. Known providers: " + providers.names() + "; aliases: " + chains.keySet() + ".");
        }
        return List.of(new RouteTarget(defaultProvider, model));
    }
}
