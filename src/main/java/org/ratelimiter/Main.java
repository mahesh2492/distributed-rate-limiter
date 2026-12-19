package org.ratelimiter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.ratelimiter.http.ClientKeyResolver;
import org.ratelimiter.http.RateLimitMiddleware;
import org.ratelimiter.limiter.*;
import org.ratelimiter.metrics.RateLimitMetrics;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) throws IOException {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        int port = Integer.parseInt(System.getenv().getOrDefault("SERVER_PORT", "8080"));
        int maxRequests = Integer.parseInt(System.getenv().getOrDefault("RATE_LIMIT_MAX_REQUESTS", "5"));
        long windowMillis = Long.parseLong(System.getenv().getOrDefault("RATE_LIMIT_WINDOW_MILLIS", "10000"));
        String backend = System.getenv().getOrDefault("LIMITER_BACKEND", "memory").toLowerCase();
        String algorithm = System.getenv().getOrDefault("LIMITER_ALGORITHM", "sliding_window_counter").toLowerCase();
        FailureMode failureMode = FailureMode.valueOf(
                System.getenv().getOrDefault("LIMITER_FAILURE_MODE", "FAIL_OPEN").toUpperCase()
        );

        // Token Bucket independent knobs (default to derived values when unset)
        int burstCapacity = Integer.parseInt(
                System.getenv().getOrDefault("LIMITER_BURST_CAPACITY", String.valueOf(maxRequests))
        );
        double refillRatePerSecond = Double.parseDouble(
                System.getenv().getOrDefault(
                        "LIMITER_REFILL_RATE_PER_SECOND",
                        String.valueOf(maxRequests / (windowMillis / 1000.0))
                )
        );

        RateLimitMetrics metrics = new RateLimitMetrics();
        JedisPool jedisPool;
        RateLimiter limiter;

        if ("redis".equals(backend)) {
            String redisHost = System.getenv().getOrDefault("REDIS_HOST", "localhost");
            int redisPort = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
            int redisTimeoutMs = Integer.parseInt(System.getenv().getOrDefault("REDIS_TIMEOUT_MS", "200"));
            int poolMaxTotal = Integer.parseInt(System.getenv().getOrDefault("REDIS_POOL_MAX_TOTAL", "32"));
            int poolMaxWaitMs = Integer.parseInt(System.getenv().getOrDefault("REDIS_POOL_MAX_WAIT_MS", "200"));

            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(poolMaxTotal);
            poolConfig.setMaxIdle(poolMaxTotal);
            poolConfig.setMinIdle(4);
            poolConfig.setBlockWhenExhausted(true);
            poolConfig.setMaxWait(Duration.ofMillis(poolMaxWaitMs));
            poolConfig.setTestOnBorrow(false);
            poolConfig.setTestWhileIdle(true);

            String redisPassword = System.getenv("REDIS_PASSWORD");
            if (redisPassword != null && !redisPassword.isBlank()) {
                jedisPool = new JedisPool(poolConfig, redisHost, redisPort, redisTimeoutMs, redisPassword);
            } else {
                jedisPool = new JedisPool(poolConfig, redisHost, redisPort, redisTimeoutMs);
            }

            RateLimiter redisLimiter = createRedisLimiter(algorithm, jedisPool);
            RateLimiter localFallback = createInMemoryLimiter(algorithm);
            limiter = new CircuitBreakerRateLimiter(redisLimiter, localFallback, metrics, 3, 5_000L);
        } else if ("memory".equals(backend)) {
            jedisPool = null;
            limiter = createInMemoryLimiter(algorithm);
        } else {
            throw new IllegalArgumentException("Unknown LIMITER_BACKEND: " + backend);
        }

        RateLimitPolicy policy = new RateLimitPolicy(
                "default-api",
                maxRequests,
                windowMillis,
                failureMode,
                burstCapacity,
                refillRatePerSecond
        );
        ExecutorService executor = Executors.newFixedThreadPool(16);

        HttpServer server = startServer(port, limiter, policy, executor, metrics, jedisPool);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down rate limiter HTTP server...");
            server.stop(1);
            executor.shutdown();
            try {
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }

            if (jedisPool != null) {
                jedisPool.close();
            }
        }));

        log.info("Distributed Rate Limiter started on port {} (backend={}, algorithm={})",
                server.getAddress().getPort(), backend, algorithm);
    }

    private static RateLimiter createRedisLimiter(String algorithm, JedisPool jedisPool) {
        return switch (algorithm) {
            case "fixed_window" -> new RedisFixedWindowLimiter(jedisPool);
            case "sliding_window_counter" -> new RedisSlidingWindowCounterLimiter(jedisPool);
            case "token_bucket" -> new RedisTokenBucketLimiter(jedisPool);
            default -> throw new IllegalArgumentException("Unknown LIMITER_ALGORITHM: " + algorithm);
        };
    }

    private static RateLimiter createInMemoryLimiter(String algorithm) {
        return switch (algorithm) {
            case "fixed_window" -> new InMemoryFixedWindowLimiter(Clock.systemUTC());
            case "sliding_window_counter" -> new InMemorySlidingWindowCounterLimiter(Clock.systemUTC());
            case "token_bucket" -> new InMemoryTokenBucketLimiter(Clock.systemUTC());
            default -> throw new IllegalArgumentException("Unknown LIMITER_ALGORITHM: " + algorithm);
        };
    }

    // Overload kept for any existing tests calling the 4-arg signature
    static HttpServer startServer(
            int port,
            RateLimiter limiter,
            RateLimitPolicy policy,
            ExecutorService executor
    ) throws IOException {
        return startServer(port, limiter, policy, executor, new RateLimitMetrics(), null);
    }

    static HttpServer startServer(
            int port,
            RateLimiter limiter,
            RateLimitPolicy policy,
            ExecutorService executor,
            RateLimitMetrics metrics,
            JedisPool jedisPool
    ) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 128);
        server.setExecutor(executor);

        ClientKeyResolver keyResolver = new ClientKeyResolver();

        server.createContext("/health", Main::handleHealth);
        server.createContext("/health/live", Main::handleHealth);
        server.createContext("/health/ready", exchange -> handleReady(exchange, jedisPool));
        server.createContext("/metrics", exchange -> handleMetrics(exchange, metrics, jedisPool));
        server.createContext("/api/v1/resource",
                new RateLimitMiddleware(limiter, policy, keyResolver, metrics, Main::handleResource));

        server.start();
        return server;
    }

    private static void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        sendJson(exchange, 200, "{\"status\":\"UP\"}");
    }

    private static void handleReady(HttpExchange exchange, JedisPool jedisPool) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        boolean ready = true;
        if (jedisPool != null) {
            try (Jedis jedis = jedisPool.getResource()) {
                ready = "PONG".equalsIgnoreCase(jedis.ping());
            } catch (Exception e) {
                log.warn("Readiness check failed: {}", e.getMessage());
                ready = false;
            }
        }
        if (ready) {
            sendJson(exchange, 200, "{\"status\":\"READY\"}");
        } else {
            sendJson(exchange, 503, "{\"status\":\"NOT_READY\"}");
        }
    }

    private static void handleMetrics(HttpExchange exchange, RateLimitMetrics metrics, JedisPool jedisPool) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        byte[] bytes = metrics.toPrometheus(jedisPool).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void handleResource(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, "{\"error\":\"Method not allowed\"}");
            return;
        }
        sendJson(exchange, 200, "{\"message\":\"Request allowed\"}");
    }

    private static void sendJson(HttpExchange exchange, int statusCode, String jsonBody) throws IOException {
        byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}