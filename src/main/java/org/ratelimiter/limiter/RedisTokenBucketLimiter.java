package org.ratelimiter.limiter;

import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisNoScriptException;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class RedisTokenBucketLimiter implements RateLimiter {

    private static final String KEY_PREFIX = "rl:tb:";

    /**
     * Atomic Token Bucket in Redis using server TIME and a Hash per client.
     *
     * KEYS[1]: bucket key (e.g. "rl:tb:api:user:1")
     * ARGV[1]: capacity (integer)
     * ARGV[2]: windowMs (integer) -> refillRatePerMs = capacity / windowMs
     *
     * Returns: { allowed (1|0), remaining, resetMs }
     */
    private static final String LUA_SCRIPT = """
            local key = KEYS[1]
            local capacity = tonumber(ARGV[1])
            local refillRatePerMs = tonumber(ARGV[2])
            local msPerToken = math.ceil(1.0 / refillRatePerMs)

            local time = redis.call('TIME')
            local nowMs = (tonumber(time[1]) * 1000) + math.floor(tonumber(time[2]) / 1000)

            local bucket = redis.call('HMGET', key, 'tokens', 'last_refill_ms')
            local tokens = tonumber(bucket[1])
            local lastRefillMs = tonumber(bucket[2])

            if tokens == nil or lastRefillMs == nil then
                tokens = capacity
                lastRefillMs = nowMs
            else
                local elapsedMs = math.max(0, nowMs - lastRefillMs)
                tokens = math.min(capacity, tokens + (elapsedMs * refillRatePerMs))
                lastRefillMs = nowMs
            end

            local allowed = 0
            local remaining = 0
            local resetMs = 0

            if tokens >= 1.0 then
                allowed = 1
                tokens = tokens - 1.0
                remaining = math.floor(tokens)
                resetMs = math.ceil((capacity - tokens) / refillRatePerMs)
            else
                allowed = 0
                remaining = 0
                local tokensNeeded = 1.0 - tokens
                resetMs = math.max(math.ceil(tokensNeeded / refillRatePerMs), msPerToken)
            end

            redis.call('HMSET', key, 'tokens', tostring(tokens), 'last_refill_ms', tostring(lastRefillMs))
            -- Expire idle buckets shortly after they would be completely refilled
            local fullRefillMs = math.ceil(capacity / refillRatePerMs)
            redis.call('PEXPIRE', key, fullRefillMs * 2)

            return { allowed, remaining, resetMs }
            """;

    private final JedisPool jedisPool;
    private final AtomicReference<String> scriptSha = new AtomicReference<>();

    public RedisTokenBucketLimiter(JedisPool jedisPool) {
        this.jedisPool = jedisPool;
    }

    @Override
    public RateLimitResult tryAcquire(String key, RateLimitPolicy policy) {
        String bucketKey = KEY_PREFIX + policy.name() + ":" + key;
        List<String> keys = List.of(bucketKey);
        List<String> args = List.of(
                String.valueOf(policy.burstCapacity()),
                String.valueOf(policy.refillRatePerMs())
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