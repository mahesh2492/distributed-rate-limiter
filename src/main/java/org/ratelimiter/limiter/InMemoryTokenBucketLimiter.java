package org.ratelimiter.limiter;

import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class InMemoryTokenBucketLimiter implements RateLimiter {

    private final Clock clock;
    private final ConcurrentHashMap<String, BucketState> buckets = new ConcurrentHashMap<>();

    public InMemoryTokenBucketLimiter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        long nowMs = clock.millis();
        double capacity = policy.burstCapacity();
        double refillRatePerMs = policy.refillRatePerMs();
        long msPerToken = (long) Math.ceil(1.0 / refillRatePerMs);


        AtomicReference<RateLimitResult> resultRef = new AtomicReference<>();

        buckets.compute(key, (k, state) -> {
            double tokens;
            long lastRefillMs;

            if (state == null) {
                tokens = capacity;
                lastRefillMs = nowMs;
            } else {
                long elapsedMs = Math.max(0L, nowMs - state.lastRefillMs);
                tokens = Math.min(capacity, state.tokens + (elapsedMs * refillRatePerMs));
                lastRefillMs = nowMs;
            }

            if (tokens >= 1.0) {
                double remainingTokens = tokens - 1.0;
                int remaining = (int) Math.floor(remainingTokens);
                long resetMs = (long) Math.ceil((capacity - remainingTokens) / refillRatePerMs);
                resultRef.set(new RateLimitResult(true, policy.maxRequests(), remaining, resetMs, 0L));
                return new BucketState(remainingTokens, lastRefillMs);
            } else {
                double tokensNeeded = 1.0 - tokens;
                long waitMs = (long) Math.ceil(tokensNeeded / refillRatePerMs);
                long retryAfterSeconds = (long) Math.ceil(waitMs / 1000.0);
                resultRef.set(new RateLimitResult(false, policy.maxRequests(), 0, Math.max(waitMs, msPerToken), retryAfterSeconds));
                return new BucketState(tokens, lastRefillMs);
            }
        });

        return resultRef.get();
    }

    private record BucketState(double tokens, long lastRefillMs) {}
}