package org.ratelimiter.limiter;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import redis.clients.jedis.JedisPool;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RedisSlidingWindowCounterLimiterIT {

    private static JedisPool pool;

    @BeforeAll
    static void setUp() {
        String host = System.getenv().getOrDefault("REDIS_HOST", "localhost");
        int port = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
        pool = new JedisPool(host, port);
    }

    @AfterAll
    static void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Test
    void enforcesSharedQuotaAcrossMultipleInstances() {
        RedisSlidingWindowCounterLimiter nodeA = new RedisSlidingWindowCounterLimiter(pool);
        RedisSlidingWindowCounterLimiter nodeB = new RedisSlidingWindowCounterLimiter(pool);

        RateLimitPolicy policy = new RateLimitPolicy("swc-it", 5, 10_000L, FailureMode.FAIL_CLOSED);
        String clientKey = "user:" + UUID.randomUUID();

        // 3 requests on Node A, 2 on Node B -> total 5 allowed
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeB.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeB.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());

        // 6th request on Node B must be rejected
        assertFalse(nodeB.tryAcquire(clientKey, policy).allowed());
    }
}