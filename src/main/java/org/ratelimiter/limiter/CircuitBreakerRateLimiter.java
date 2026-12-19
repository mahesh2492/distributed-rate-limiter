package org.ratelimiter.limiter;

import org.ratelimiter.metrics.RateLimitMetrics;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class CircuitBreakerRateLimiter implements RateLimiter {

    private final RateLimiter primary;
    private final RateLimiter fallback;
    private final RateLimitMetrics metrics;
    private final int failureThreshold;
    private final long openDurationMillis;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicLong openUntilMillis = new AtomicLong(0);

    public CircuitBreakerRateLimiter(
            RateLimiter primary,
            RateLimiter fallback,
            RateLimitMetrics metrics,
            int failureThreshold,
            long openDurationMillis
    ) {
        this.primary = primary;
        this.fallback = fallback;
        this.metrics = metrics;
        this.failureThreshold = failureThreshold;
        this.openDurationMillis = openDurationMillis;
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        long now = System.currentTimeMillis();
        if (now < openUntilMillis.get()) {
            metrics.setCircuitOpen(true);
            metrics.recordFallback();
            return fallback.tryAcquire(key, policy);
        }

        try {
            RateLimitResult result = primary.tryAcquire(key, policy);
            consecutiveFailures.set(0);
            metrics.setCircuitOpen(false);
            return result;
        } catch (RuntimeException ex) {
            int failures = consecutiveFailures.incrementAndGet();
            if (failures >= failureThreshold) {
                openUntilMillis.set(now + openDurationMillis);
                metrics.setCircuitOpen(true);
            }
            metrics.recordFallback();
            return fallback.tryAcquire(key, policy);
        }
    }
}