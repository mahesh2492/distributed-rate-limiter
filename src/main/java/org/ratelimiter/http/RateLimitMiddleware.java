package org.ratelimiter.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.ratelimiter.limiter.RateLimiter;
import org.ratelimiter.metrics.RateLimitMetrics;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public class RateLimitMiddleware implements HttpHandler {

    private static final Logger log = LoggerFactory.getLogger(RateLimitMiddleware.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private record RateLimitErrorResponse(String error, long retryAfterSeconds) {}

    private final RateLimiter rateLimiter;
    private final RateLimitPolicy policy;
    private final ClientKeyResolver keyResolver;
    private final RateLimitMetrics metrics;
    private final HttpHandler next;

    // Existing 4-arg constructor kept for backward compatibility with tests
    public RateLimitMiddleware(
            RateLimiter rateLimiter,
            RateLimitPolicy policy,
            ClientKeyResolver keyResolver,
            HttpHandler next
    ) {
        this(rateLimiter, policy, keyResolver, new RateLimitMetrics(), next);
    }

    public RateLimitMiddleware(
            RateLimiter rateLimiter,
            RateLimitPolicy policy,
            ClientKeyResolver keyResolver,
            RateLimitMetrics metrics,
            HttpHandler next
    ) {
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.keyResolver = Objects.requireNonNull(keyResolver, "keyResolver must not be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics must not be null");
        this.next = Objects.requireNonNull(next, "next handler must not be null");
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
        String clientKey = keyResolver.resolveKey(exchange);

        long startNanos = System.nanoTime();
        RateLimitResult result;
        try {
            result = rateLimiter.tryAcquire(clientKey, policy);
        } catch (RuntimeException ex) {
            metrics.recordError(System.nanoTime() - startNanos);
            log.error("{\"event\":\"rate_limit_error\",\"requestId\":\"{}\",\"clientKey\":\"{}\",\"policy\":\"{}\",\"error\":\"{}\"}",
                    requestId, clientKey, policy.name(), ex.getMessage());
            throw ex;
        }
        long elapsedNanos = System.nanoTime() - startNanos;

        Headers responseHeaders = exchange.getResponseHeaders();
        responseHeaders.set("X-RateLimit-Limit", String.valueOf(result.limit()));
        responseHeaders.set("X-RateLimit-Remaining", String.valueOf(result.remaining()));
        responseHeaders.set("X-RateLimit-Reset", String.valueOf(result.resetAfterSeconds()));
        if (requestId != null && !requestId.isBlank()) {
            responseHeaders.set("X-Request-Id", requestId);
        }

        if (!result.allowed()) {
            metrics.recordBlocked(elapsedNanos);
            log.info("{\"event\":\"rate_limit_blocked\",\"requestId\":\"{}\",\"clientKey\":\"{}\",\"policy\":\"{}\",\"retryAfterSeconds\":{}}",
                    requestId, clientKey, policy.name(), result.retryAfterSeconds());

            responseHeaders.set("Retry-After", String.valueOf(result.retryAfterSeconds()));
            responseHeaders.set("Content-Type", "application/json");
            byte[] body = OBJECT_MAPPER.writeValueAsString(
                    new RateLimitErrorResponse("Too Many Requests", result.retryAfterSeconds())
            ).getBytes(StandardCharsets.UTF_8);

            exchange.sendResponseHeaders(429, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
            return;
        }

        metrics.recordAllowed(elapsedNanos);
        next.handle(exchange);
    }
}