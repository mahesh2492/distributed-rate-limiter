# ADR 0004: Token Bucket Algorithm (Phase 4)

## Status
Accepted

## Context
Phase 3 (`SlidingWindowCounter`) mitigated Fixed Window's 2× boundary burst while keeping O(1) memory per key, but window-based counters still couple burst tolerance to the window length and can force uneven wait times after exhaustion.

## Decision
- Implement **Token Bucket** in both `InMemoryTokenBucketLimiter` and `RedisTokenBucketLimiter`.
- Derive `capacity = maxRequests` and `refillRatePerMs = maxRequests / windowMs` from `RateLimitPolicy` for compatibility with existing policy config.
- Store `tokens` and `last_refill_ms` inside a single Redis Hash updated atomically via Lua using `redis.call('TIME')`, expiring idle buckets after `2 * windowMs`.
- Wire `token_bucket` into `Main.java` via `LIMITER_ALGORITHM=token_bucket`.
- Verify behavior with:
    - `InMemoryTokenBucketLimiterTest#allowsBurstThenRefillsAtSteadyRate` (`mvn test`)
    - `RedisTokenBucketLimiterIT#enforcesSharedTokenBucketAcrossMultipleInstances` (`mvn verify`)

## Trade-offs & Known Limitations
- **Floating-point precision:** Computing continuous token refills with floating-point math in Lua can introduce tiny rounding drift over long intervals.
- **Coupled policy fields:** Currently `capacity` and `refillRate` are both derived from `maxRequests` and `windowMillis`; a future policy evolution could expose `burstCapacity` and `refillRatePerSecond` independently.
- **Redis Hash overhead:** Slightly more bytes per key than a single integer string counter, though still O(1) per client.

## Next Step
Add mocked unit tests for `RedisTokenBucketLimiter` (mirroring `RedisFixedWindowLimiterUnitTest`) or expose independent `burstCapacity` / `refillRate` knobs on `RateLimitPolicy`.