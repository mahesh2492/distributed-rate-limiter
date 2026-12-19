# Distributed Rate Limiter (Java 17)

A production-grade HTTP rate limiter service built in pure Java 17 (`com.sun.net.httpserver.HttpServer`) and Redis, implemented incrementally with atomic Lua scripts, deterministic tests, and Architecture Decision Records (ADRs).

## Architecture
![Distributed Rate Limiter Architecture](docs/architecture.png)
- **Edge Load Balancer:** Nginx 1.27 (`:8080`) with HTTP/1.1 upstream keepalive pooling, `X-Forwarded-For` normalization, and `X-Request-Id` propagation.
- **Stateless Limiter Nodes:** 3× Java 17 JVM instances (`limiter-node-1/2/3`) running behind Nginx with graceful shutdown hooks.
- **Shared State:** Redis 7-alpine with password authentication (`REDIS_PASSWORD`), tuned `JedisPool`, and atomic Lua scripts using Redis server `TIME`.
- **Resilience & Observability:**
    - `CircuitBreakerRateLimiter` with local in-memory fallback (opens after threshold failures to avoid stalling on Redis timeouts).
    - Separate `/health/live` (JVM liveness) and `/health/ready` (Redis ping readiness) probes.
    - Zero-dependency Prometheus metrics at `/metrics` (counters, decision latency, circuit state, Jedis pool gauges).
    - Structured JSON logging for errors and `429` blocks with `X-Request-Id`.
- **Abuse Protection:** `ClientKeyExtractor` with proxy trust boundaries (`TRUST_PROXY`), key-length capping, and character sanitization to bound Redis key cardinality.

## Algorithms
- **Fixed Window** (`fixed_window`): O(1) single counter. Fast baseline; vulnerable to 2× boundary bursts.
- **Sliding Window Counter** (`sliding_window_counter`): O(1) two-window weighted counter in Redis Lua. Smooths boundary bursts.
- **Token Bucket** (`token_bucket`): O(1) Redis Hash (`tokens`, `last_refill_ms`) with decoupled `burstCapacity` and `refillRatePerSecond`.

## Endpoints
| Endpoint | Method | Purpose |
| :--- | :--- | :--- |
| `/api/v1/resource` | `GET` | Rate-limited resource (`200` allowed, `429` with `Retry-After` when exceeded) |
| `/health` | `GET` | Basic health check (`200 {"status":"UP"}`) |
| `/health/live` | `GET` | Liveness probe (`200 {"status":"UP"}`) |
| `/health/ready` | `GET` | Readiness probe — pings Redis (`200 READY` / `503 NOT_READY`) |
| `/metrics` | `GET` | Prometheus text exposition metrics and Jedis pool gauges |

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
| `TRUST_PROXY` | `false` | Trust `X-Forwarded-For` header (set `true` behind Nginx) |
| `RATE_LIMIT_MAX_REQUESTS` | `5` | Quota per window (Fixed / Sliding Window) |
| `RATE_LIMIT_WINDOW_MILLIS` | `10000` | Window size in ms |
| `LIMITER_BURST_CAPACITY` | `maxRequests` | Token Bucket max instant burst |
| `LIMITER_REFILL_RATE_PER_SECOND` | `maxRequests / (windowMillis / 1000.0)` | Token Bucket sustained refill rate |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | Redis endpoint |
| `REDIS_PASSWORD` | *(unset)* | Optional Redis `AUTH` password |
| `REDIS_TIMEOUT_MS` | `200` | Socket/connection timeout for Redis |
| `REDIS_POOL_MAX_TOTAL` | `32` | Max Jedis pool connections |
| `REDIS_POOL_MAX_WAIT_MS` | `200` | Max wait time to borrow a connection |

## Running with Docker Compose
Start the full stack (`nginx` + 3× `limiter-node` + authenticated `redis`):

```powershell
docker compose up --build -d
docker compose ps
```

### Verify the operational endpoints through Nginx:
```
curl.exe http://localhost:8080/health/live
curl.exe http://localhost:8080/health/ready
curl.exe http://localhost:8080/metrics

.\test-rate-limiter.ps1
```

### Test Redis outage degradation & readiness probe recovery:
```
docker pause rate-limiter-redis
curl.exe -i http://localhost:8080/health/ready       # 503 NOT_READY
curl.exe -i http://localhost:8080/api/v1/resource    # 200 OK (graceful fallback)
docker unpause rate-limiter-redis
curl.exe -i http://localhost:8080/health/ready       # 200 READY
```
## Load Testing
```
k6 run load-test-nginx.js
```

## Benchmarks (k6)

Environment: Local Docker Compose (Nginx 1.27 edge LB → 3× Java 17 nodes → Redis 7-alpine with password auth), Token Bucket (`burst=5`, `refill=0.5/s`).

| Scenario | VUs | Duration | Total Reqs | Throughput | Allowed (`200`) | Blocked (`429`) | Errors | Avg | Median | p(95) | Max |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Direct nodes (pre-hardening, single hot key) | 10 | 15s | 8,219 | 546.7 req/s | 12 | 8,207 | 0 | 17.97ms | 3.94ms | 49.70ms | 97.24ms |
| Nginx LB + hardening (hot key + 10-tenant) | 10 | 32s (15s each) | 47,431 | 1,481.9 req/s | 132 | 47,299 | 0 | 6.09ms | 5.61ms | 10.02ms | 80.38ms |

*Atomicity verified:* `132` allowed matches the exact theoretical ceiling (`12` for the single hot key + `10 × 12 = 120` for the 10-tenant scenario).


### Running Tests
```
# Unit tests (no external dependencies)
mvn test

# Unit + Integration tests (requires Redis running on localhost:6379)
mvn verify
```