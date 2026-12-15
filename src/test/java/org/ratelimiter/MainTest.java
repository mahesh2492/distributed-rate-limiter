package org.ratelimiter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.ratelimiter.limiter.InMemoryFixedWindowLimiter;
import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class MainTest {

    private static final class MutableClock extends Clock {
        private final AtomicLong currentMillis;

        private MutableClock(long initialMillis) {
            this.currentMillis = new AtomicLong(initialMillis);
        }

        void advanceMillis(long deltaMillis) {
            currentMillis.addAndGet(deltaMillis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(currentMillis.get());
        }

        @Override
        public long millis() {
            return currentMillis.get();
        }
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private MutableClock clock;
    private ExecutorService executor;
    private HttpServer server;
    private HttpClient client;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        clock = new MutableClock(10_000L);
        InMemoryFixedWindowLimiter limiter = new InMemoryFixedWindowLimiter(clock);
        RateLimitPolicy policy = new RateLimitPolicy("test-api", 2, 10_000L, FailureMode.FAIL_OPEN);
        executor = Executors.newFixedThreadPool(4);

        server = Main.startServer(0, limiter, policy, executor);
        int boundPort = server.getAddress().getPort();
        baseUrl = "http://localhost:" + boundPort;
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    void healthEndpointRespondsWithoutRateLimiting() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                .GET()
                .build();

        HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, res.statusCode());
        assertTrue(res.headers().firstValue("X-RateLimit-Limit").isEmpty());
        JsonNode json = OBJECT_MAPPER.readTree(res.body());
        assertEquals("UP", json.path("status").asText());
    }

    @Test
    void allowsWithinLimitAndReturns429WithStandardHeadersWhenExceeded() throws Exception {
        HttpRequest req1 = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/resource"))
                .header("X-User-Id", "alice")
                .GET()
                .build();

        // Request 1 -> 200 OK, remaining = 1
        HttpResponse<String> res1 = client.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res1.statusCode());
        assertEquals("2", res1.headers().firstValue("X-RateLimit-Limit").orElse(""));
        assertEquals("1", res1.headers().firstValue("X-RateLimit-Remaining").orElse(""));
        assertEquals("10", res1.headers().firstValue("X-RateLimit-Reset").orElse(""));
        assertTrue(res1.headers().firstValue("Retry-After").isEmpty());

        // Request 2 -> 200 OK, remaining = 0
        HttpResponse<String> res2 = client.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, res2.statusCode());
        assertEquals("0", res2.headers().firstValue("X-RateLimit-Remaining").orElse(""));

        // Request 3 -> 429 Too Many Requests
        HttpResponse<String> res3 = client.send(req1, HttpResponse.BodyHandlers.ofString());
        assertEquals(429, res3.statusCode());
        assertEquals("2", res3.headers().firstValue("X-RateLimit-Limit").orElse(""));
        assertEquals("0", res3.headers().firstValue("X-RateLimit-Remaining").orElse(""));
        assertEquals("10", res3.headers().firstValue("X-RateLimit-Reset").orElse(""));
        assertEquals("10", res3.headers().firstValue("Retry-After").orElse(""));

        JsonNode errorJson = OBJECT_MAPPER.readTree(res3.body());
        assertEquals("Too Many Requests", errorJson.path("error").asText());
        assertEquals(10L, errorJson.path("retryAfterSeconds").asLong());
    }

    @Test
    void isolatesClientsByUserIdAndForwardedIp() throws Exception {
        HttpRequest aliceReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/resource"))
                .header("X-User-Id", "alice")
                .GET()
                .build();
        HttpRequest bobReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/resource"))
                .header("X-User-Id", "bob")
                .GET()
                .build();
        HttpRequest ipReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/resource"))
                .header("X-Forwarded-For", "203.0.113.42, 10.0.0.1")
                .GET()
                .build();

        // Exhaust Alice's limit (2)
        assertEquals(200, client.send(aliceReq, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, client.send(aliceReq, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(429, client.send(aliceReq, HttpResponse.BodyHandlers.ofString()).statusCode());

        // Bob and IP-based client remain unaffected
        assertEquals(200, client.send(bobReq, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, client.send(ipReq, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void restoresAccessAfterWindowRollsOver() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/resource"))
                .header("X-Api-Key", "key-123")
                .GET()
                .build();

        assertEquals(200, client.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200, client.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(429, client.send(req, HttpResponse.BodyHandlers.ofString()).statusCode());

        // Advance clock past the 10,000 ms window
        clock.advanceMillis(10_000L);

        HttpResponse<String> afterWindow = client.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, afterWindow.statusCode());
        assertEquals("1", afterWindow.headers().firstValue("X-RateLimit-Remaining").orElse(""));
    }
}