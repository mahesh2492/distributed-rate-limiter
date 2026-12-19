package org.ratelimiter.limiter;

import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class InMemorySlidingWindowCounterLimiterTest {

    @Test
    void throttlesBoundaryBurstAcrossWindowEdge() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:09.900Z"));
        InMemorySlidingWindowCounterLimiter limiter = new InMemorySlidingWindowCounterLimiter(clock);
        RateLimitPolicy policy = new RateLimitPolicy("boundary-burst", 5, 10_000L, FailureMode.FAIL_OPEN);
        String clientKey = "user:burst-client";

        // 5 requests at end of Window 1 (00:09.900)
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire(clientKey, policy).allowed(),
                    "Request " + (i + 1) + " in window 1 should be allowed");
        }

        // 200 ms later (00:10.100): 99% of Window 1 still overlaps -> weighted count is 4.95
        clock.advanceMillis(200);
        int allowedInWindow2 = 0;
        for (int i = 0; i < 5; i++) {
            if (limiter.tryAcquire(clientKey, policy).allowed()) {
                allowedInWindow2++;
            }
        }

        // Unlike Fixed Window (which allowed 5), Sliding Window Counter rejects all 5!
        assertEquals(0, allowedInWindow2,
                "Sliding window counter should block the immediate 2x boundary burst");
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