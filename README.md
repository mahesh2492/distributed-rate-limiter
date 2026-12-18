# Distributed Rate Limiter

A framework-independent, production-style rate limiter built in pure Java 17 (JDK `HttpServer`, zero Spring Boot overhead) designed incrementally across 6 phases—starting with an atomic in-memory fixed window and progressing to distributed Redis Lua scripts, Token Bucket / Sliding Window algorithms, and multi-node testing.

## Current Status

- **Phase 1 — In-Memory Fixed Window (Complete):** Core domain contracts (`FailureMode`, `RateLimitPolicy`, `RateLimitResult`, `RateLimiter`), thread-safe `InMemoryFixedWindowLimiter` with injected `java.time.Clock`, `ClientKeyResolver`, `RateLimitMiddleware`, and full unit/concurrency/HTTP tests.
- **Phase 2 — Distributed Fixed Window with Redis + Lua (Next):** Shared state via `jedis`, atomic Lua script using `redis.call('TIME')`, `EVALSHA` with `NOSCRIPT` fallback, and `FAIL_OPEN` / `FAIL_CLOSED` behavior.

## Architecture (Phase 1)

```text
HTTP Client
    |
    v
JDK HttpServer (Main, FixedThreadPool: 16)
    |-- GET /health -------------> handleHealth() -> 200 {"status":"UP"}
    |
    |-- GET /api/v1/resource ----> RateLimitMiddleware (HttpHandler Decorator)
                                       |
                                       |-- 1. ClientKeyResolver
                                       |      X-User-Id       -> user:<id>
                                       |      X-Api-Key       -> apikey:<key>
                                       |      X-Forwarded-For -> ip:<first-ip>
                                       |      RemoteAddr      -> ip:<addr>
                                       |
                                       |-- 2. InMemoryFixedWindowLimiter
                                       |      Composite key: policy.name() + ":" + key
                                       |      Atomic ConcurrentHashMap.compute(...)
                                       |      Injected Clock for deterministic rollovers
                                       |
                                       |-- 3. Attach headers:
                                       |      X-RateLimit-Limit
                                       |      X-RateLimit-Remaining
                                       |      X-RateLimit-Reset
                                       |
                                       +-- allowed == false -> 429 Too Many Requests + Retry-After
                                       +-- allowed == true  -> handleResource() -> 200 OK
