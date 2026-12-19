package org.ratelimiter.metrics;

import redis.clients.jedis.JedisPool;

import java.util.concurrent.atomic.AtomicLong;

public final class RateLimitMetrics {

    private final AtomicLong allowed = new AtomicLong();
    private final AtomicLong blocked = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong fallbackUsed = new AtomicLong();
    private final AtomicLong circuitOpen = new AtomicLong();
    private final AtomicLong totalLatencyNanos = new AtomicLong();
    private final AtomicLong totalRequests = new AtomicLong();

    public void recordAllowed(long latencyNanos) {
        allowed.incrementAndGet();
        recordLatency(latencyNanos);
    }

    public void recordBlocked(long latencyNanos) {
        blocked.incrementAndGet();
        recordLatency(latencyNanos);
    }

    public void recordError(long latencyNanos) {
        errors.incrementAndGet();
        recordLatency(latencyNanos);
    }

    public void recordFallback() {
        fallbackUsed.incrementAndGet();
    }

    public void setCircuitOpen(boolean open) {
        circuitOpen.set(open ? 1 : 0);
    }

    private void recordLatency(long latencyNanos) {
        totalLatencyNanos.addAndGet(latencyNanos);
        totalRequests.incrementAndGet();
    }

    public String toPrometheus(JedisPool jedisPool) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("# HELP rate_limit_requests_total Total rate limiter decisions.\n");
        sb.append("# TYPE rate_limit_requests_total counter\n");
        sb.append("rate_limit_requests_total{outcome=\"allowed\"} ").append(allowed.get()).append('\n');
        sb.append("rate_limit_requests_total{outcome=\"blocked\"} ").append(blocked.get()).append('\n');
        sb.append("rate_limit_requests_total{outcome=\"error\"} ").append(errors.get()).append('\n');
        sb.append("rate_limit_fallback_total ").append(fallbackUsed.get()).append('\n');
        sb.append("rate_limit_circuit_open ").append(circuitOpen.get()).append('\n');
        sb.append("rate_limit_latency_ms_sum ").append(totalLatencyNanos.get() / 1_000_000.0).append('\n');
        sb.append("rate_limit_latency_ms_count ").append(totalRequests.get()).append('\n');

        if (jedisPool != null) {
            sb.append("jedis_pool_active ").append(jedisPool.getNumActive()).append('\n');
            sb.append("jedis_pool_idle ").append(jedisPool.getNumIdle()).append('\n');
            sb.append("jedis_pool_waiters ").append(jedisPool.getNumWaiters()).append('\n');
        }
        return sb.toString();
    }
}