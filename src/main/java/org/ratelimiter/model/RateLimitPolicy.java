package org.ratelimiter.model;

import java.util.Objects;

public record RateLimitPolicy(
        String name,
        int maxRequests,
        long windowMillis,
        FailureMode failureMode,
        int burstCapacity,
        double refillRatePerSecond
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

        if (burstCapacity <= 0) {
            throw new IllegalArgumentException("burstCapacity must be > 0");
        }
        if (refillRatePerSecond <= 0.0) {
            throw new IllegalArgumentException("refillRatePerSecond must be > 0");
        }
    }

    /**
     * Backward-compatible constructor: derives burstCapacity = maxRequests
     * and refillRatePerSecond = maxRequests / (windowMillis / 1000.0).
     */
    public RateLimitPolicy(String name, int maxRequests, long windowMillis, FailureMode failureMode) {
        this(
                name,
                maxRequests,
                windowMillis,
                failureMode,
                maxRequests,
                maxRequests / (windowMillis / 1000.0)
        );
    }

    public double refillRatePerMs() {
        return refillRatePerSecond / 1000.0;
    }
}