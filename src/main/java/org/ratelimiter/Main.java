package org.ratelimiter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.ratelimiter.http.ClientKeyResolver;
import org.ratelimiter.http.RateLimitMiddleware;
import org.ratelimiter.limiter.*;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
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

        JedisPool jedisPool;
        RateLimiter limiter;

        if ("redis".equals(backend)) {
            String redisHost = System.getenv().getOrDefault("REDIS_HOST", "localhost");
            int redisPort = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
            jedisPool = new JedisPool(redisHost, redisPort);
            limiter = createRedisLimiter(algorithm, jedisPool);
        } else if ("memory".equals(backend)) {
            jedisPool = null;
            limiter = createInMemoryLimiter(algorithm);
        } else {
            jedisPool = null;
            throw new IllegalArgumentException("Unknown LIMITER_BACKEND: " + backend);
        }

        RateLimitPolicy policy = new RateLimitPolicy("default-api", maxRequests, windowMillis, FailureMode.FAIL_OPEN);
        ExecutorService executor = Executors.newFixedThreadPool(16);

        HttpServer server = startServer(port, limiter, policy, executor);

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
    static HttpServer startServer(
            int port,
            RateLimiter limiter,
            RateLimitPolicy policy,
            ExecutorService executor
    ) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 128);
        server.setExecutor(executor);

        ClientKeyResolver keyResolver = new ClientKeyResolver();

        server.createContext("/health", Main::handleHealth);
        server.createContext("/api/v1/resource",
                new RateLimitMiddleware(limiter, policy, keyResolver, Main::handleResource));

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