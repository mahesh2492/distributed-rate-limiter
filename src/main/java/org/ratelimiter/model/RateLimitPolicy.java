package org.ratelimiter.model;

import java.util.Objects;

public record RateLimitPolicy(
        String name,
        int maxRequests,
        long windowMillis,
        FailureMode failureMode
) {
    public RateLimitPolicy {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Policy name must not be null or blank");
        }
        name = name.trim();
        if (maxRequests <= 0) {
            throw new IllegalArgumentException("maxRequests must be positive");
        }
        if (windowMillis <= 0) {
            throw new IllegalArgumentException("windowMillis must be positive");
        }
        Objects.requireNonNull(failureMode, "failureMode must not be null");
    }
}