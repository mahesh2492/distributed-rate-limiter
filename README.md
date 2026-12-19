# Distributed Rate Limiter (Java 17)

A production-grade HTTP rate limiter service built in pure Java 17 (`com.sun.net.httpserver.HttpServer`) and Redis, implemented incrementally with atomic Lua scripts, deterministic tests, and Architecture Decision Records (ADRs).

## Algorithms
- **Fixed Window** (`fixed_window`): O(1) single counter. Fast baseline; vulnerable to 2× boundary bursts.
- **Sliding Window Counter** (`sliding_window_counter`): O(1) two-window weighted counter in Redis Lua. Smooths boundary bursts.
- **Token Bucket** (`token_bucket`): O(1) Redis Hash (`tokens`, `last_refill_ms`) with decoupled `burstCapacity` and `refillRatePerSecond`.

## Architecture Decisions
- [ADR 0001: In-Memory Fixed Window](docs/adr/0001-in-memory-fixed-window.md)
- [ADR 0002: Redis Lua Atomic Execution](docs/adr/0002-redis-lua-atomic-execution.md)
- [ADR 0003: Sliding Window Counter](docs/adr/0003-sliding-window-counter.md)
- [ADR 0004: Token Bucket](docs/adr/0004-token-bucket.md)

## Configuration (Environment Variables)
| Variable | Default | Description |
| :--- | :--- | :--- |
| `SERVER_PORT` | `8080` | HTTP server port |
| `LIMITER_BACKEND` | `memory` | `memory` or `redis` |
| `LIMITER_ALGORITHM` | `sliding_window_counter` | `fixed_window`, `sliding_window_counter`, or `token_bucket` |
| `LIMITER_FAILURE_MODE` | `FAIL_OPEN` | `FAIL_OPEN` or `FAIL_CLOSED` when Redis is unreachable |
| `RATE_LIMIT_MAX_REQUESTS` | `5` | Quota per window (Fixed / Sliding Window) |
| `RATE_LIMIT_WINDOW_MILLIS` | `10000` | Window size in ms |
| `LIMITER_BURST_CAPACITY` | `maxRequests` | Token Bucket max instant burst |
| `LIMITER_REFILL_RATE_PER_SECOND` | `maxRequests / (windowMillis / 1000.0)` | Token Bucket sustained refill rate |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis endpoint |
| `REDIS_TIMEOUT_MS` | `200` | Socket/connection timeout for Redis |
| `REDIS_POOL_MAX_TOTAL` | `32` | Max Jedis pool connections |
| `REDIS_POOL_MAX_WAIT_MS` | `200` | Max wait time to borrow a connection |

## Running Tests
```powershell
# Unit tests (no external dependencies)
mvn test

# Unit + Integration tests (requires Redis running on localhost:6379)
mvn verify