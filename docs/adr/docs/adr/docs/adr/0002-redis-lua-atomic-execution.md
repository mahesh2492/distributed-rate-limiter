# ADR 0002: Move from In-Memory to Redis + Atomic Lua Execution

## Status
Accepted (superseded for boundary bursts by ADR 0003)

## Context
Phase 1 (`InMemoryFixedWindowLimiter`) keeps state inside a single JVM. Behind a load balancer with multiple instances, each node tracks its own counter—so a client hitting 3 nodes gets 3× the allowed quota. It also loses all state on restart.

## Decision
- Store rate-limit counters in Redis via Jedis (`RedisFixedWindowLimiter`).
- Execute the read-increment-expire sequence inside a single Lua script using `EVALSHA` (with `NOSCRIPT` fallback to `SCRIPT LOAD`).
- Use Redis server time (`redis.call('TIME')`) instead of application node clocks to avoid clock skew across JVMs.
- Support configurable `FAIL_OPEN` / `FAIL_CLOSED` behavior on Redis exceptions.
- Isolate Redis integration tests in `src/it/java` (`maven-failsafe-plugin`) so `mvn test` stays fast and dependency-free.

## Trade-offs & Known Limitations
- **Added network hop & dependency:** Every request now pays ~1–2 ms Redis round-trip latency and introduces a Redis availability dependency.
- **Fixed Window boundary burst:** A client can send `maxRequests` at the end of window N (e.g., `00:09.900`) and another `maxRequests` at the start of window N+1 (`00:10.100`), achieving **2× the limit in ~200 ms**.
    - *Reproduced by:* `InMemoryFixedWindowLimiterTest#demonstratesFixedWindowBoundaryBurstAllowsDoubleTraffic`.
- **Pool tuning:** `JedisPoolConfig` still needs `maxWait` and auth/TLS configuration for production hardening.

## Next Step
Introduce **Sliding Window Counter** (Phase 3) to eliminate the 2× boundary burst while keeping O(1) memory per key in Redis.