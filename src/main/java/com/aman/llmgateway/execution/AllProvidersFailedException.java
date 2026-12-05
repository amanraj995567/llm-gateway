package com.aman.llmgateway.execution;

import java.util.List;
import java.util.stream.Collectors;

/** Every provider in the chain was tried (or skipped as unhealthy) and none answered. */
public class AllProvidersFailedException extends RuntimeException {

    private final List<AttemptFailure> failures;

    public AllProvidersFailedException(List<AttemptFailure> failures) {
        super("All providers failed: " + failures.stream()
                .map(AttemptFailure::describe)
                .collect(Collectors.joining("; ")));
        this.failures = List.copyOf(failures);
    }

    public List<AttemptFailure> failures() {
        return failures;
    }
}
