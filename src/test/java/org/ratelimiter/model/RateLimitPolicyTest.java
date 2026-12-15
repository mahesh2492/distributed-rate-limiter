package org.ratelimiter.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RateLimitPolicyTest {
    @Test
    void createsValidPolicyAndTrimsName() {
        RateLimitPolicy policy = new RateLimitPolicy("  default-api  ", 100, 60_000L, FailureMode.FAIL_OPEN);

        assertEquals("default-api", policy.name());
        assertEquals(100, policy.maxRequests());
        assertEquals(60_000L, policy.windowMillis());
        assertEquals(FailureMode.FAIL_OPEN, policy.failureMode());
    }

    @Test
    void rejectsNullOrBlankName() {
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy(null, 10, 1_000L, FailureMode.FAIL_OPEN));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy("   ", 10, 1_000L, FailureMode.FAIL_OPEN));
    }

    @Test
    void rejectsNonPositiveMaxRequestsOrWindowMillis() {
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy("api", 0, 1_000L, FailureMode.FAIL_OPEN));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy("api", -5, 1_000L, FailureMode.FAIL_OPEN));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy("api", 10, 0L, FailureMode.FAIL_OPEN));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy("api", 10, -100L, FailureMode.FAIL_OPEN));
    }

    @Test
    void rejectsNullFailureMode() {
        assertThrows(NullPointerException.class,
                () -> new RateLimitPolicy("api", 10, 1_000L, null));
    }

    @Test
    void enforcesRateLimitResultInvariants() {
        RateLimitResult allowed = RateLimitResult.allowed(10, 9, 60L);
        assertTrue(allowed.allowed());
        assertEquals(0L, allowed.retryAfterSeconds());

        RateLimitResult rejected = RateLimitResult.rejected(10, 15L, 15L);
        assertFalse(rejected.allowed());
        assertEquals(0, rejected.remaining());
        assertEquals(15L, rejected.retryAfterSeconds());

        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitResult(true, 10, 5, 10L, 1L));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitResult(false, 10, 0, 10L, 0L));
    }
}