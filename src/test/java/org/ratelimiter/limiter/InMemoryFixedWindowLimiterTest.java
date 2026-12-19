package org.ratelimiter.limiter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryFixedWindowLimiterTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong currentMillis;
        private final ZoneId zone;

        private MutableClock(long initialMillis) {
            this.currentMillis = new AtomicLong(initialMillis);
            this.zone = ZoneOffset.UTC;
        }

        void advanceMillis(long deltaMillis) {
            currentMillis.addAndGet(deltaMillis);
        }

        void setMillis(long newMillis) {
            currentMillis.set(newMillis);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(currentMillis.get());
        }

        @Override
        public long millis() {
            return currentMillis.get();
        }
    }

    private MutableClock clock;
    private InMemoryFixedWindowLimiter limiter;

    @BeforeEach
    void setUp() {
        // Start cleanly at t = 10,000 ms (aligned to a 10s window)
        clock = new MutableClock(10_000L);
        limiter = new InMemoryFixedWindowLimiter(clock);
    }

    @Test
    void allowsUpToMaxRequestsAndRejectsExcessWithinWindow() {
        RateLimitPolicy policy = new RateLimitPolicy("api-read", 3, 10_000L, FailureMode.FAIL_OPEN);

        RateLimitResult r1 = limiter.tryAcquire("user-1", policy);
        assertTrue(r1.allowed());
        assertEquals(3, r1.limit());
        assertEquals(2, r1.remaining());
        assertEquals(10L, r1.resetAfterSeconds());
        assertEquals(0L, r1.retryAfterSeconds());

        RateLimitResult r2 = limiter.tryAcquire("user-1", policy);
        assertTrue(r2.allowed());
        assertEquals(1, r2.remaining());

        RateLimitResult r3 = limiter.tryAcquire("user-1", policy);
        assertTrue(r3.allowed());
        assertEquals(0, r3.remaining());

        // 4th request inside the same window must be rejected
        RateLimitResult r4 = limiter.tryAcquire("user-1", policy);
        assertFalse(r4.allowed());
        assertEquals(3, r4.limit());
        assertEquals(0, r4.remaining());
        assertEquals(10L, r4.resetAfterSeconds());
        assertEquals(10L, r4.retryAfterSeconds());
    }

    @Test
    void resetsQuotaWhenWindowRollsOver() {
        RateLimitPolicy policy = new RateLimitPolicy("api-read", 2, 10_000L, FailureMode.FAIL_OPEN);

        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertFalse(limiter.tryAcquire("user-1", policy).allowed());

        // Advance past window end (10,000 + 10,000 = 20,000 ms)
        clock.advanceMillis(10_000L);

        RateLimitResult afterReset = limiter.tryAcquire("user-1", policy);
        assertTrue(afterReset.allowed());
        assertEquals(1, afterReset.remaining());
        assertEquals(10L, afterReset.resetAfterSeconds());
    }

    @Test
    void roundsResetAfterSecondsUpSoSubSecondRemainingNeverReturnsZero() {
        RateLimitPolicy policy = new RateLimitPolicy("api-read", 1, 10_000L, FailureMode.FAIL_OPEN);

        // Move to 19,900 ms -> only 100 ms remaining in [10,000, 20,000)
        clock.setMillis(19_900L);

        assertTrue(limiter.tryAcquire("user-1", policy).allowed());

        RateLimitResult rejected = limiter.tryAcquire("user-1", policy);
        assertFalse(rejected.allowed());
        assertEquals(1L, rejected.resetAfterSeconds());
        assertEquals(1L, rejected.retryAfterSeconds());
    }

    @Test
    void isolatesCountersAcrossDifferentKeysAndPolicies() {
        RateLimitPolicy readPolicy = new RateLimitPolicy("read", 1, 10_000L, FailureMode.FAIL_OPEN);
        RateLimitPolicy writePolicy = new RateLimitPolicy("write", 1, 10_000L, FailureMode.FAIL_OPEN);

        assertTrue(limiter.tryAcquire("user-1", readPolicy).allowed());
        assertFalse(limiter.tryAcquire("user-1", readPolicy).allowed());

        // Same user under a different policy has an independent bucket
        assertTrue(limiter.tryAcquire("user-1", writePolicy).allowed());

        // Different user under the same policy has an independent bucket
        assertTrue(limiter.tryAcquire("user-2", readPolicy).allowed());
    }

    @Test
    void demonstratesFixedWindowBoundaryBurstLimitation() {
        RateLimitPolicy policy = new RateLimitPolicy("burst-demo", 3, 10_000L, FailureMode.FAIL_OPEN);

        // 3 requests at 19,900 ms (end of window 1)
        clock.setMillis(19_900L);
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());

        // 3 more requests 200 ms later at 20,100 ms (start of window 2) -> 6 requests in 200 ms
        clock.setMillis(20_100L);
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
        assertTrue(limiter.tryAcquire("user-1", policy).allowed());
    }

    @Test
    void enforcesExactLimitUnderHighConcurrency() throws Exception {
        int limit = 25;
        int concurrentThreads = 20;
        int requestsPerThread = 5; // 20 * 5 = 100 total requests
        RateLimitPolicy policy = new RateLimitPolicy("concurrent-api", limit, 60_000L, FailureMode.FAIL_OPEN);

        ExecutorService pool = Executors.newFixedThreadPool(concurrentThreads);
        CountDownLatch readyLatch = new CountDownLatch(concurrentThreads);
        CountDownLatch startGate = new CountDownLatch(1);

        try {
            List<Callable<Integer>> tasks = new ArrayList<>(concurrentThreads);
            for (int t = 0; t < concurrentThreads; t++) {
                tasks.add(() -> {
                    readyLatch.countDown();
                    startGate.await();
                    int threadAllowed = 0;
                    for (int i = 0; i < requestsPerThread; i++) {
                        if (limiter.tryAcquire("shared-client", policy).allowed()) {
                            threadAllowed++;
                        }
                    }
                    return threadAllowed;
                });
            }

            List<Future<Integer>> futures = new ArrayList<>(concurrentThreads);
            for (Callable<Integer> task : tasks) {
                futures.add(pool.submit(task));
            }

            assertTrue(readyLatch.await(5, TimeUnit.SECONDS));
            startGate.countDown();

            int allowedCount = 0;
            for (Future<Integer> future : futures) {
                allowedCount += future.get(5, TimeUnit.SECONDS);
            }

            assertEquals(limit, allowedCount);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsInvalidArguments() {
        RateLimitPolicy policy = new RateLimitPolicy("api", 5, 10_000L, FailureMode.FAIL_OPEN);

        assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire(null, policy));
        assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire("   ", policy));
        assertThrows(NullPointerException.class, () -> limiter.tryAcquire("user-1", null));
    }

    @Test
    void demonstratesFixedWindowBoundaryBurstAllowsDoubleTraffic() {
        // Policy: max 5 requests per 10-second window
        RateLimitPolicy policy = new RateLimitPolicy("boundary-burst", 5, 10_000L, FailureMode.FAIL_OPEN);
        String clientKey = "user:burst-client";

        // Window 1: [00:00.000, 00:10.000)
        // Client sends 5 requests at the very end of Window 1 (00:09.900)
        clock.advanceMillis(9_900);
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire(clientKey, policy).allowed(),
                    "Request " + (i + 1) + " at end of window 1 should be allowed");
        }

        // Window 2: [00:10.000, 00:20.000)
        // Just 200 ms later (00:10.100), client sends 5 more requests
        clock.advanceMillis(200);
        int allowedInWindow2 = 0;
        for (int i = 0; i < 5; i++) {
            if (limiter.tryAcquire(clientKey, policy).allowed()) {
                allowedInWindow2++;
            }
        }

        // Proof of the flaw: Fixed Window resets at 00:10.000, so all 5 are allowed again.
        // Total: 10 requests in 200 ms (2x the configured limit of 5 per 10 s).
        assertEquals(5, allowedInWindow2,
                "Fixed window allows a full second batch 200ms later (10 reqs in 200ms)");
    }


}