package com.aman.llmgateway.execution;

import org.slf4j.MDC;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * The total time budget for one client request, shared by every provider attempt and retry.
 *
 * <p>Without it, a chain of three providers with a 60s read timeout each, plus a retry per
 * provider, could keep a caller waiting six minutes. Every attempt goes through {@link #run},
 * so each one gets whichever is shorter: its own timeout or the time the request has left.
 */
public final class RequestDeadline {

    private final long startNanos = System.nanoTime();
    private final long budgetNanos;

    public RequestDeadline(Duration budget) {
        this.budgetNanos = budget.toNanos();
    }

    public boolean hasTimeLeft() {
        return remainingNanos() > 0;
    }

    public long elapsedMillis() {
        return elapsedNanos() / 1_000_000;
    }

    /**
     * Runs one attempt within the time the request has left.
     *
     * <p>If the call's own limit ends before the budget does, it simply runs on this thread and
     * that limit applies. Only when the budget is the tighter limit does the call move to a virtual
     * thread, so the caller can stop waiting at the deadline; the call is then interrupted, which
     * closes its HTTP connection.
     *
     * @param ownLimit how long the call can take on its own (its HTTP timeouts), or null if unknown
     * @throws DeadlineExceededException if there is no time left, or the call outlives the budget
     */
    public <T> T run(Supplier<T> call, Duration ownLimit) {
        long remaining = remainingNanos();
        if (remaining <= 0) {
            throw new DeadlineExceededException();
        }
        if (ownLimit != null && ownLimit.toNanos() < remaining) {
            return call.get();
        }
        return runBounded(call, remaining);
    }

    private static <T> T runBounded(Supplier<T> call, long timeoutNanos) {
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        FutureTask<T> task = new FutureTask<>(() -> {
            // Keep the request id on log lines written by the call.
            if (mdc != null) {
                MDC.setContextMap(mdc);
            }
            return call.get();
        });
        Thread.ofVirtual().name("provider-call").start(task);
        try {
            return task.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            throw new DeadlineExceededException();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            if (e.getCause() instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a provider", e);
        }
    }

    private long remainingNanos() {
        return budgetNanos - elapsedNanos();
    }

    private long elapsedNanos() {
        return System.nanoTime() - startNanos;
    }
}
