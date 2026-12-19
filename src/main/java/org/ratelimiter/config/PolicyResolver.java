package org.ratelimiter.config;

import org.ratelimiter.model.FailureMode;
import org.ratelimiter.model.RateLimitPolicy;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class PolicyResolver {

    private final RateLimitPolicy defaultPolicy;
    private final Map<String, RateLimitPolicy> apiKeyPolicies = new ConcurrentHashMap<>();
    private final Map<String, RateLimitPolicy> tierPolicies = new ConcurrentHashMap<>();

    public PolicyResolver(RateLimitPolicy defaultPolicy, FailureMode failureMode) {
        this.defaultPolicy = defaultPolicy;
        // Built-in tiers (override via env or API key mapping as needed)
        tierPolicies.put("free", new RateLimitPolicy("free", 5, 10_000L, failureMode, 5, 0.5));
        tierPolicies.put("pro", new RateLimitPolicy("pro", 100, 10_000L, failureMode, 100, 10.0));
        tierPolicies.put("enterprise", new RateLimitPolicy("enterprise", 1000, 10_000L, failureMode, 1000, 100.0));
    }

    public void registerApiKey(String apiKey, String tier) {
        RateLimitPolicy policy = tierPolicies.get(tier.toLowerCase());
        if (policy != null) {
            apiKeyPolicies.put(apiKey, policy);
        }
    }

    public RateLimitPolicy resolve(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return defaultPolicy;
        }
        return apiKeyPolicies.getOrDefault(apiKey, defaultPolicy);
    }
}