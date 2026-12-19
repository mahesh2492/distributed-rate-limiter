package limiter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ratelimiter.limiter.RedisFixedWindowLimiter;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RedisFixedWindowLimiterIT {

    private JedisPool poolA;
    private JedisPool poolB;
    private RedisFixedWindowLimiter nodeA;
    private RedisFixedWindowLimiter nodeB;
    private String testKey;

    @BeforeEach
    void setUp() {
        poolA = new JedisPool("localhost", 6379);
        poolB = new JedisPool("localhost", 6379);
        nodeA = new RedisFixedWindowLimiter(poolA);
        nodeB = new RedisFixedWindowLimiter(poolB);
        testKey = "user:" + UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        nodeA.close();
        nodeB.close();
    }

    @Test
    void enforcesSingleGlobalLimitAcrossMultipleLimiterInstances() {
        RateLimitPolicy policy = new RateLimitPolicy("shared-fw", 3, 10_000L, FailureMode.FAIL_OPEN);

        // Request 1 hits Node A
        RateLimitResult r1 = nodeA.tryAcquire(testKey, policy);
        assertTrue(r1.allowed());
        assertEquals(2, r1.remaining());

        // Request 2 hits Node B
        RateLimitResult r2 = nodeB.tryAcquire(testKey, policy);
        assertTrue(r2.allowed());
        assertEquals(1, r2.remaining());

        // Request 3 hits Node A
        RateLimitResult r3 = nodeA.tryAcquire(testKey, policy);
        assertTrue(r3.allowed());
        assertEquals(0, r3.remaining());

        // Request 4 hits Node B -> must be rejected
        RateLimitResult r4 = nodeB.tryAcquire(testKey, policy);
        assertFalse(r4.allowed());
        assertEquals(0, r4.remaining());
        assertTrue(r4.retryAfterSeconds() >= 1L);
    }

    @Test
    void recoversFromNoScriptAfterScriptFlush() {
        RateLimitPolicy policy = new RateLimitPolicy("noscript-fw", 2, 10_000L, FailureMode.FAIL_OPEN);

        // First call loads and caches script SHA
        assertTrue(nodeA.tryAcquire(testKey, policy).allowed());

        // Simulate Redis restart / script cache eviction
        try (Jedis jedis = poolA.getResource()) {
            jedis.scriptFlush();
        }

        // Next call must reload transparently and still enforce the existing counter
        RateLimitResult r2 = nodeA.tryAcquire(testKey, policy);
        assertTrue(r2.allowed());
        assertEquals(0, r2.remaining());

        RateLimitResult r3 = nodeA.tryAcquire(testKey, policy);
        assertFalse(r3.allowed());
    }

    @Test
    void failOpenAllowsRequestsWhenRedisIsUnreachable() {
        try (RedisFixedWindowLimiter deadNode = new RedisFixedWindowLimiter(new JedisPool("localhost", 6399))) {
            RateLimitPolicy policy = new RateLimitPolicy("fail-open-api", 5, 10_000L, FailureMode.FAIL_OPEN);

            RateLimitResult result = deadNode.tryAcquire(testKey, policy);
            assertTrue(result.allowed());
            assertEquals(5, result.limit());
            assertEquals(5, result.remaining());
            assertEquals(0L, result.retryAfterSeconds());
        }
    }

    @Test
    void failClosedRejectsRequestsWhenRedisIsUnreachable() {
        try (RedisFixedWindowLimiter deadNode = new RedisFixedWindowLimiter(new JedisPool("localhost", 6399))) {
            RateLimitPolicy policy = new RateLimitPolicy("fail-closed-api", 5, 10_000L, FailureMode.FAIL_CLOSED);

            RateLimitResult result = deadNode.tryAcquire(testKey, policy);
            assertFalse(result.allowed());
            assertEquals(5, result.limit());
            assertEquals(0, result.remaining());
            assertEquals(10L, result.retryAfterSeconds());
        }
    }
}