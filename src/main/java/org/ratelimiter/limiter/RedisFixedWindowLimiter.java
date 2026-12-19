package org.ratelimiter.limiter;

import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.exceptions.JedisNoScriptException;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public class RedisFixedWindowLimiter implements RateLimiter, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RedisFixedWindowLimiter.class);

    private static final String FIXED_WINDOW_LUA = """
            local max_requests = tonumber(ARGV[1])
            local window_millis = tonumber(ARGV[2])

            local time_parts = redis.call('TIME')
            local now_millis = (tonumber(time_parts[1]) * 1000) + math.floor(tonumber(time_parts[2]) / 1000)

            local window_start = math.floor(now_millis / window_millis) * window_millis
            local window_end = window_start + window_millis
            local remaining_millis = math.max(1, window_end - now_millis)

            local bucket_key = KEYS[1] .. ':' .. tostring(window_start)
            local current = tonumber(redis.call('GET', bucket_key) or '0')

            if current < max_requests then
                local new_count = redis.call('INCR', bucket_key)
                if new_count == 1 then
                    redis.call('PEXPIRE', bucket_key, remaining_millis + 1000)
                end
                return {1, max_requests - new_count, remaining_millis}
            else
                return {0, 0, remaining_millis}
            end
            """;

    private final JedisPool jedisPool;
    private final AtomicReference<String> scriptSha = new AtomicReference<>();

    public RedisFixedWindowLimiter(JedisPool jedisPool) {
        this.jedisPool = Objects.requireNonNull(jedisPool, "jedisPool must not be null");
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be null or blank");
        }
        Objects.requireNonNull(policy, "policy must not be null");

        String keyPrefix = "rl:fw:" + policy.name() + ":" + key.trim();
        List<String> keys = List.of(keyPrefix);
        List<String> args = List.of(
                String.valueOf(policy.maxRequests()),
                String.valueOf(policy.windowMillis())
        );

        try (Jedis jedis = jedisPool.getResource()) {
            List<?> response = executeLuaScript(jedis, keys, args);
            long allowedFlag = ((Number) response.get(0)).longValue();
            int remaining = ((Number) response.get(1)).intValue();
            long remainingMillis = Math.max(1L, ((Number) response.get(2)).longValue());
            long resetAfterSeconds = toCeilingSeconds(remainingMillis);

            if (allowedFlag == 1L) {
                return RateLimitResult.allowed(policy.maxRequests(), remaining, resetAfterSeconds);
            }
            return RateLimitResult.rejected(policy.maxRequests(), resetAfterSeconds, resetAfterSeconds);
        } catch (JedisException e) {
            log.warn("Redis error for key={}, policy={}, failureMode={}: {}",
                    keyPrefix, policy.name(), policy.failureMode(), e.getMessage());
            return handleRedisFailure(policy);
        }
    }

    private List<?> executeLuaScript(Jedis jedis, List<String> keys, List<String> args) {
        String sha = scriptSha.get();
        if (sha == null) {
            sha = jedis.scriptLoad(FIXED_WINDOW_LUA);
            scriptSha.set(sha);
        }

        try {
            return (List<?>) jedis.evalsha(sha, keys, args);
        } catch (JedisNoScriptException e) {
            log.info("Redis script cache miss (NOSCRIPT); reloading fixed-window Lua script");
            String reloadedSha = jedis.scriptLoad(FIXED_WINDOW_LUA);
            scriptSha.set(reloadedSha);
            return (List<?>) jedis.evalsha(reloadedSha, keys, args);
        }
    }

    private RateLimitResult handleRedisFailure(RateLimitPolicy policy) {
        long windowSeconds = toCeilingSeconds(policy.windowMillis());
        if (policy.failureMode() == FailureMode.FAIL_OPEN) {
            return RateLimitResult.allowed(policy.maxRequests(), policy.maxRequests(), windowSeconds);
        }
        return RateLimitResult.rejected(policy.maxRequests(), windowSeconds, windowSeconds);
    }

    private static long toCeilingSeconds(long millis) {
        return (Math.max(1L, millis) + 999L) / 1000L;
    }

    @Override
    public void close() {
        jedisPool.close();
    }
}