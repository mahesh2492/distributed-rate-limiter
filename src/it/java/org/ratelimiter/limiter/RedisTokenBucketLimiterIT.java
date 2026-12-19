package org.ratelimiter.limiter;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import redis.clients.jedis.JedisPool;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RedisTokenBucketLimiterIT {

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
    void enforcesSharedTokenBucketAcrossMultipleInstances() {
        RedisTokenBucketLimiter nodeA = new RedisTokenBucketLimiter(pool);
        RedisTokenBucketLimiter nodeB = new RedisTokenBucketLimiter(pool);

        RateLimitPolicy policy = new RateLimitPolicy("tb-it", 5, 10_000L, FailureMode.FAIL_CLOSED);
        String clientKey = "user:" + UUID.randomUUID();

        // 3 on Node A, 2 on Node B -> consumes burst capacity of 5
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeB.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeB.tryAcquire(clientKey, policy).allowed());
        assertTrue(nodeA.tryAcquire(clientKey, policy).allowed());

        // 6th request on Node B is rejected
        assertFalse(nodeB.tryAcquire(clientKey, policy).allowed());
    }
}