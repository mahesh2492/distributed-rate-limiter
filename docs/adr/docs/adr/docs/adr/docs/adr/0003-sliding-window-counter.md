# ADR 0003: Sliding Window Counter (Phase 3)

## Status
Accepted

## Context
Phase 2 (`RedisFixedWindowLimiter`) solved multi-instance state sharing and clock skew via Redis Lua scripts, but Fixed Window allows a **2× boundary burst** (e.g., 5 requests at `00:09.900` and 5 more at `00:10.100`).
- *Reproduced by:* `InMemoryFixedWindowLimiterTest#demonstratesFixedWindowBoundaryBurstAllowsDoubleTraffic`.

## Decision
- Implement **Sliding Window Counter** in both `InMemorySlidingWindowCounterLimiter` and `RedisSlidingWindowCounterLimiter`.
- Compute the weighted request estimate inside an atomic Redis Lua script using `redis.call('TIME')`:
  `estimatedCount = prevCount * (1 - elapsedInCurrent / windowMs) + currCount`.
- Keep two window keys per client (`currKey` and `prevKey`) with TTL `2 * windowMs + 1000 ms` so memory stays **O(1) per client** while smoothing boundary bursts.
- Verify the boundary-burst fix deterministically in `InMemorySlidingWindowCounterLimiterTest#throttlesBoundaryBurstAcrossWindowEdge` (`0` requests allowed at `00:10.100` vs. `5` in Fixed Window).

## Trade-offs & Known Limitations
- **Approximate vs. exact:** Sliding Window Counter assumes requests in the previous window were evenly distributed. If all 5 requests hit at `00:09.900`, the weighted count decays linearly rather than dropping all at once at `00:19.900` (which only a **Sliding Window Log** with `O(maxRequests)` Redis `ZSET` memory can do).
- **Smoothness vs. burst tolerance:** It throttles sudden spikes cleanly, but doesn't deliberately allow short, controlled bursts like a **Token Bucket** would.
- **2 Redis key lookups per request:** Still one network round trip (via Lua), with slightly more key churn than a single fixed-window key.

## Next Step
Add **Token Bucket** (for burst-tolerant APIs) and wire algorithm selection into `Main.java` via configuration.