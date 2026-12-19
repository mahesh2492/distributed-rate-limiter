# ADR 0001: In-Memory Fixed Window Rate Limiter (Phase 1)

## Status
Accepted (superseded for multi-instance deployments by ADR 0002)

## Context
We needed a clean, working baseline for our rate limiter service in pure Java 17—establishing immutable domain models (`RateLimitPolicy`, `RateLimitResult`), client identification (`ClientKeyResolver`), and standard HTTP semantics (`X-RateLimit-*` and `Retry-After` headers in `RateLimitMiddleware`) without introducing external infrastructure right away.

## Decision
- Implement `InMemoryFixedWindowLimiter` using thread-safe in-memory state (`ConcurrentHashMap` / atomic counters) for single-node rate limiting.
- Inject a `java.time.Clock` into the limiter so unit tests can control time deterministically without `Thread.sleep(...)`.
- Enforce rate limits via `RateLimitMiddleware` returning `429 Too Many Requests` with standard `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, and `Retry-After` headers.

## Trade-offs & Known Limitations
- **Single-JVM state:** Counters live strictly inside one process's heap. Behind a load balancer with `N` instances, a client can consume up to **`N ×` the configured quota**, and all state is lost on restart.
- **Unbounded memory risk:** Without background eviction/TTL cleanup, unique client keys (e.g., rotating IPs) can accumulate in memory over time.
- **Clock skew across nodes:** Relying on local JVM clocks makes window boundaries inconsistent if multiple instances are deployed.
- **Fixed Window boundary burst:** A client can send `maxRequests` at the end of window `N` (e.g., `00:09.900`) and another `maxRequests` at the start of window `N+1` (`00:10.100`), achieving **2× the limit in ~200 ms**.
    - *Reproduced by:* `InMemoryFixedWindowLimiterTest#demonstratesFixedWindowBoundaryBurstAllowsDoubleTraffic`.

## Next Step
Move rate-limit state out of the JVM into **Redis with atomic Lua execution** (ADR 0002) so all service instances share a single source of truth and server clock.