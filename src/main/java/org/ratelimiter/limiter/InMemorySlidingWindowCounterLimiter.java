package org.ratelimiter.limiter;

import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

public class InMemorySlidingWindowCounterLimiter implements RateLimiter {

    private final Clock clock;
    private final ConcurrentHashMap<String, WindowState> windows = new ConcurrentHashMap<>();

    public InMemorySlidingWindowCounterLimiter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        long nowMs = clock.millis();
        long windowMs = policy.windowMillis();
        long currentWindowStart = (nowMs / windowMs) * windowMs;
        long elapsedInCurrent = nowMs - currentWindowStart;
        double prevWeight = 1.0 - ((double) elapsedInCurrent / windowMs);
        long resetMs = windowMs - elapsedInCurrent;

        AtomicReference<RateLimitResult> resultRef = new AtomicReference<>();

        windows.compute(key, (k, state) -> {
            long prevCount = 0;
            long currCount = 0;

            if (state != null) {
                if (state.windowStartMs == currentWindowStart) {
                    prevCount = state.prevCount;
                    currCount = state.currCount;
                } else if (state.windowStartMs == currentWindowStart - windowMs) {
                    prevCount = state.currCount;
                    currCount = 0;
                }
                // else: more than 1 full window has passed -> both reset to 0
            }

            double estimatedCount = (prevCount * prevWeight) + currCount;

            if (estimatedCount + 1.0 <= policy.maxRequests()) {
                long newCurrCount = currCount + 1;
                int remaining = (int) Math.max(0, Math.floor(policy.maxRequests() - (estimatedCount + 1.0)));
                resultRef.set(new RateLimitResult(true, policy.maxRequests(), remaining, resetMs, 0L));
                return new WindowState(currentWindowStart, prevCount, newCurrCount);
            } else {
                long retryAfterSeconds = (long) Math.ceil(resetMs / 1000.0);
                resultRef.set(new RateLimitResult(false, policy.maxRequests(), 0, resetMs, retryAfterSeconds));
                return new WindowState(currentWindowStart, prevCount, currCount);
            }
        });

        return resultRef.get();
    }

    private record WindowState(long windowStartMs, long prevCount, long currCount) {}
}