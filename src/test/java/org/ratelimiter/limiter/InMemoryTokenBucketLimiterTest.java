package org.ratelimiter.limiter;

import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryTokenBucketLimiterTest {

    @Test
    void allowsBurstThenRefillsAtSteadyRate() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00.000Z"));
        InMemoryTokenBucketLimiter limiter = new InMemoryTokenBucketLimiter(clock);
        // capacity = 5, refill = 5 / 10s = 0.5 tokens/sec (1 token every 2s)
        RateLimitPolicy policy = new RateLimitPolicy("tb-api", 5, 10_000L, FailureMode.FAIL_OPEN);
        String clientKey = "user:tb-client";

        // Consume full burst of 5 immediately
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire(clientKey, policy).allowed(),
                    "Burst request " + (i + 1) + " should be allowed");
        }

        // 6th request right away is rejected
        RateLimitResult rejected = limiter.tryAcquire(clientKey, policy);
        assertFalse(rejected.allowed());
        assertEquals(2L, rejected.retryAfterSeconds());

        // Advance 1,900 ms: still less than 1 full token -> rejected
        clock.advanceMillis(1_900);
        assertFalse(limiter.tryAcquire(clientKey, policy).allowed());

        // Advance 100 ms more (total 2,000 ms): 1 full token refilled -> allowed
        clock.advanceMillis(100);
        assertTrue(limiter.tryAcquire(clientKey, policy).allowed());

        // Next request immediately after is rejected again
        assertFalse(limiter.tryAcquire(clientKey, policy).allowed());
    }

    static class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) { this.current = initial; }
        void advanceMillis(long ms) { this.current = this.current.plusMillis(ms); }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }
}