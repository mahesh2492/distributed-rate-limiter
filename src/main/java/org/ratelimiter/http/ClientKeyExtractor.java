package org.ratelimiter.http;

import com.sun.net.httpserver.HttpExchange;

import java.util.regex.Pattern;

public final class ClientKeyExtractor {

    private static final int MAX_KEY_LENGTH = 64;
    private static final Pattern SAFE_KEY = Pattern.compile("^[a-zA-Z0-9._:-]+$");
    private final boolean trustProxy;

    public ClientKeyExtractor(boolean trustProxy) {
        this.trustProxy = trustProxy;
    }

    public String extractApiKey(HttpExchange exchange) {
        String apiKey = exchange.getRequestHeaders().getFirst("X-API-Key");
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        String trimmed = apiKey.trim();
        if (trimmed.length() > MAX_KEY_LENGTH || !SAFE_KEY.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed;
    }

    public String extractClientKey(HttpExchange exchange, String apiKey) {
        if (apiKey != null) {
            return "key:" + apiKey;
        }
        if (trustProxy) {
            String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                // First hop is the original client set/normalized by Nginx
                String firstIp = forwarded.split(",")[0].trim();
                if (firstIp.length() <= MAX_KEY_LENGTH && SAFE_KEY.matcher(firstIp).matches()) {
                    return "ip:" + firstIp;
                }
            }
        }
        String remote = exchange.getRemoteAddress().getAddress().getHostAddress();
        return "ip:" + remote;
    }
}