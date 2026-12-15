package org.ratelimiter.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.ratelimiter.limiter.RateLimiter;
import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public class RateLimitMiddleware implements HttpHandler {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private record RateLimitErrorResponse(String error, long retryAfterSeconds) {}

    private final RateLimiter rateLimiter;
    private final RateLimitPolicy policy;
    private final ClientKeyResolver keyResolver;
    private final HttpHandler next;

    public RateLimitMiddleware(
            RateLimiter rateLimiter,
            RateLimitPolicy policy,
            ClientKeyResolver keyResolver,
            HttpHandler next
    ) {
        this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter must not be null");
        this.policy = Objects.requireNonNull(policy, "policy must not be null");
        this.keyResolver = Objects.requireNonNull(keyResolver, "keyResolver must not be null");
        this.next = Objects.requireNonNull(next, "next handler must not be null");
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        String clientKey = keyResolver.resolveKey(exchange);
        RateLimitResult result = rateLimiter.tryAcquire(clientKey, policy);

        Headers responseHeaders = exchange.getResponseHeaders();
        responseHeaders.set("X-RateLimit-Limit", String.valueOf(result.limit()));
        responseHeaders.set("X-RateLimit-Remaining", String.valueOf(result.remaining()));
        responseHeaders.set("X-RateLimit-Reset", String.valueOf(result.resetAfterSeconds()));

        if (!result.allowed()) {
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

        next.handle(exchange);
    }
}