package org.ratelimiter.limiter;

import org.ratelimiter.model.RateLimitPolicy;
import org.ratelimiter.model.RateLimitResult;

public interface RateLimiter {
    RateLimitResult tryAcquire(String key, RateLimitPolicy policy);
}
