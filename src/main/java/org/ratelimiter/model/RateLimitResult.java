package org.ratelimiter.model;

public record RateLimitResult(
        boolean allowed,
        int limit,
        int remaining,
        long resetAfterSeconds,
        long retryAfterSeconds
) {
    public RateLimitResult {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (remaining < 0 || remaining > limit) {
            throw new IllegalArgumentException("remaining must be between 0 and limit");
        }
        if (resetAfterSeconds < 0) {
            throw new IllegalArgumentException("resetAfterSeconds must be non-negative");
        }
        if (allowed && retryAfterSeconds != 0) {
            throw new IllegalArgumentException("retryAfterSeconds must be 0 when request is allowed");
        }
        if (!allowed && retryAfterSeconds <= 0) {
            throw new IllegalArgumentException("retryAfterSeconds must be positive when request is rejected");
        }
    }

    public static RateLimitResult allowed(int limit, int remaining, long resetAfterSeconds) {
        return new RateLimitResult(true, limit, remaining, resetAfterSeconds, 0L);
    }

    public static RateLimitResult rejected(int limit, long resetAfterSeconds, long retryAfterSeconds) {
        return new RateLimitResult(false, limit, 0, resetAfterSeconds, retryAfterSeconds);
    }
}