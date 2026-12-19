package org.ratelimiter.limiter;

import org.junit.jupiter.api.Test;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisConnectionException;
import redis.clients.jedis.exceptions.JedisNoScriptException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RedisFixedWindowLimiterUnitTest {

    @Test
    void failOpenAllowsRequestWhenRedisConnectionFails() {
        JedisPool pool = mock(JedisPool.class);
        when(pool.getResource()).thenThrow(new JedisConnectionException("Connection refused"));

        RedisFixedWindowLimiter limiter = new RedisFixedWindowLimiter(pool);
        RateLimitPolicy policy = new RateLimitPolicy("api", 5, 10_000L, FailureMode.FAIL_OPEN);

        RateLimitResult result = limiter.tryAcquire("user:1", policy);

        assertTrue(result.allowed());
        assertEquals(5, result.limit());
        assertEquals(5, result.remaining());
        assertEquals(0L, result.retryAfterSeconds());
    }

    @Test
    void failClosedRejectsRequestWhenRedisConnectionFails() {
        JedisPool pool = mock(JedisPool.class);
        when(pool.getResource()).thenThrow(new JedisConnectionException("Connection refused"));

        RedisFixedWindowLimiter limiter = new RedisFixedWindowLimiter(pool);
        RateLimitPolicy policy = new RateLimitPolicy("api", 5, 10_000L, FailureMode.FAIL_CLOSED);

        RateLimitResult result = limiter.tryAcquire("user:1", policy);

        assertFalse(result.allowed());
        assertEquals(5, result.limit());
        assertEquals(0, result.remaining());
        assertEquals(10L, result.retryAfterSeconds());
    }

    @Test
    void reloadsLuaScriptAndRetriesOnNoScriptException() {
        JedisPool pool = mock(JedisPool.class);
        Jedis jedis = mock(Jedis.class);
        when(pool.getResource()).thenReturn(jedis);

        when(jedis.scriptLoad(anyString())).thenReturn("sha1-loaded");
        when(jedis.evalsha(anyString(), anyList(), anyList()))
                .thenThrow(new JedisNoScriptException("NOSCRIPT"))
                .thenReturn(List.of(1L, 4L, 5000L)); // allowed=1, remaining=4, resetMs=5000

        RedisFixedWindowLimiter limiter = new RedisFixedWindowLimiter(pool);
        RateLimitPolicy policy = new RateLimitPolicy("api", 5, 10_000L, FailureMode.FAIL_OPEN);

        RateLimitResult result = limiter.tryAcquire("user:1", policy);

        assertTrue(result.allowed());
        assertEquals(4, result.remaining());
        verify(jedis, atLeastOnce()).scriptLoad(anyString());
        verify(jedis, times(2)).evalsha(anyString(), anyList(), anyList());
    }
}