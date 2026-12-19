package org.ratelimiter.limiter;

import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisNoScriptException;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class RedisSlidingWindowCounterLimiter implements RateLimiter {

    private static final String KEY_PREFIX = "rl:swc:";

    /**
     * Atomic Sliding Window Counter in Redis using server TIME.
     *
     * KEYS[1]: base key prefix for the client (e.g. "rl:swc:api:user:1")
     * ARGV[1]: maxRequests (integer)
     * ARGV[2]: windowMs (integer)
     *
     * Returns: { allowed (1|0), remaining, resetMs }
     */
    private static final String LUA_SCRIPT = """
            local baseKey = KEYS[1]
            local maxRequests = tonumber(ARGV[1])
            local windowMs = tonumber(ARGV[2])

            local time = redis.call('TIME')
            local nowMs = (tonumber(time[1]) * 1000) + math.floor(tonumber(time[2]) / 1000)

            local currentWindowStart = math.floor(nowMs / windowMs) * windowMs
            local prevWindowStart = currentWindowStart - windowMs
            local elapsedInCurrent = nowMs - currentWindowStart
            local resetMs = windowMs - elapsedInCurrent

            local currKey = baseKey .. ':' .. tostring(currentWindowStart)
            local prevKey = baseKey .. ':' .. tostring(prevWindowStart)

            local currCount = tonumber(redis.call('GET', currKey) or '0')
            local prevCount = tonumber(redis.call('GET', prevKey) or '0')

            local prevWeight = 1.0 - (elapsedInCurrent / windowMs)
            local estimatedCount = (prevCount * prevWeight) + currCount

            if (estimatedCount + 1.0) <= maxRequests then
                local newCurr = redis.call('INCR', currKey)
                if newCurr == 1 then
                    -- Keep key alive slightly longer than 2 windows so it can serve as prevKey
                    redis.call('PEXPIRE', currKey, windowMs * 2 + 1000)
                end
                local remaining = math.max(0, math.floor(maxRequests - (estimatedCount + 1.0)))
                return { 1, remaining, resetMs }
            else
                return { 0, 0, resetMs }
            end
            """;

    private final JedisPool jedisPool;
    private final AtomicReference<String> scriptSha = new AtomicReference<>();

    public RedisSlidingWindowCounterLimiter(JedisPool jedisPool) {
        this.jedisPool = jedisPool;
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        String baseKey = KEY_PREFIX + policy.name() + ":" + key;
        List<String> keys = List.of(baseKey);
        List<String> args = List.of(
                String.valueOf(policy.maxRequests()),
                String.valueOf(policy.windowMillis())
        );

        try (Jedis jedis = jedisPool.getResource()) {
            @SuppressWarnings("unchecked")
            List<Long> response = (List<Long>) executeLuaScript(jedis, keys, args);

            boolean allowed = response.get(0) == 1L;
            int remaining = response.get(1).intValue();
            long resetMs = response.get(2);
            long retryAfterSeconds = allowed ? 0L : (long) Math.ceil(resetMs / 1000.0);

            return new RateLimitResult(allowed, policy.maxRequests(), remaining, resetMs, retryAfterSeconds);
        } catch (Exception e) {
            return handleFailure(policy);
        }
    }

    private Object executeLuaScript(Jedis jedis, List<String> keys, List<String> args) {
        String sha = scriptSha.get();
        if (sha == null) {
            sha = jedis.scriptLoad(LUA_SCRIPT);
            scriptSha.set(sha);
        }
        try {
            return jedis.evalsha(sha, keys, args);
        } catch (JedisNoScriptException e) {
            String reloadedSha = jedis.scriptLoad(LUA_SCRIPT);
            scriptSha.set(reloadedSha);
            return jedis.evalsha(reloadedSha, keys, args);
        }
    }

    private RateLimitResult handleFailure(RateLimitPolicy policy) {
        if (policy.failureMode() == FailureMode.FAIL_OPEN) {
            return new RateLimitResult(true, policy.maxRequests(), policy.maxRequests(), policy.windowMillis(), 0L);
        }
        long retryAfterSeconds = (long) Math.ceil(policy.windowMillis() / 1000.0);
        return new RateLimitResult(false, policy.maxRequests(), 0, policy.windowMillis(), retryAfterSeconds);
    }
}