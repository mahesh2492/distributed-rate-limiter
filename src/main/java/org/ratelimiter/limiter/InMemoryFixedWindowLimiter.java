package org.ratelimiter.limiter;

import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class InMemoryFixedWindowLimiter implements RateLimiter {

    private record WindowState(long windowStartMillis, int count) {}

    private final Clock clock;
    private final ConcurrentHashMap<String, WindowState> windows = new ConcurrentHashMap<>();

    public InMemoryFixedWindowLimiter() {
        this(Clock.systemUTC());
    }

    public InMemoryFixedWindowLimiter(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be null or blank");
        }
        Objects.requireNonNull(policy, "policy must not be null");

        long nowMillis = clock.millis();
        long windowMillis = policy.windowMillis();
        long windowStart = (nowMillis / windowMillis) * windowMillis;
        long windowEnd = windowStart + windowMillis;
        long remainingMillis = Math.max(1L, windowEnd - nowMillis);
        long resetAfterSeconds = (remainingMillis + 999L) / 1000L;

        String compositeKey = policy.name() + ":" + key.trim();
        AtomicReference<RateLimitResult> decision = new AtomicReference<>();

        windows.compute(compositeKey, (k, current) -> {
            if (current == null || current.windowStartMillis() != windowStart) {
                int remaining = policy.maxRequests() - 1;
                decision.set(RateLimitResult.allowed(policy.maxRequests(), remaining, resetAfterSeconds));
                return new WindowState(windowStart, 1);
            }

            if (current.count() < policy.maxRequests()) {
                int newCount = current.count() + 1;
                int remaining = policy.maxRequests() - newCount;
                decision.set(RateLimitResult.allowed(policy.maxRequests(), remaining, resetAfterSeconds));
                return new WindowState(windowStart, newCount);
            }

            decision.set(RateLimitResult.rejected(policy.maxRequests(), resetAfterSeconds, resetAfterSeconds));
            return current;
        });

        return decision.get();
    }
}