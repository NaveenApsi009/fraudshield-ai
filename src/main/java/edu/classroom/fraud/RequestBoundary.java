package edu.classroom.fraud;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class RequestBoundary extends OncePerRequestFilter {
    private static final String REQUEST_ID = RequestBoundary.class.getName() + ".id";
    private static final long MAX_API_BODY_BYTES = 262_144L;

    private final ObjectMapper json;
    private final Set<String> allowedHosts;
    private final int rateLimitPerMinute;
    private final String requiredApiKey;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;

        Bucket(int capacity) {
            this.tokens = capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized int tryConsume(int maxPerMinute) {
            long now = System.nanoTime();
            double elapsedSec = (now - lastRefillNanos) / 1_000_000_000.0;
            tokens = Math.min(maxPerMinute, tokens + elapsedSec * (maxPerMinute / 60.0));
            lastRefillNanos = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return (int) Math.floor(tokens);
            }
            return -1;
        }
    }

    public RequestBoundary(
            ObjectMapper json,
            @Value("${copilot.allowed-hosts}") String hosts,
            @Value("${copilot.security.rate-limit-per-minute:600}") int rateLimitPerMinute,
            @Value("${copilot.security.api-key:}") String requiredApiKey) {
        this.json = json;
        this.allowedHosts = Set.copyOf(Arrays.stream(hosts.toLowerCase(Locale.ROOT).split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).toList());
        this.rateLimitPerMinute = Math.max(30, rateLimitPerMinute);
        this.requiredApiKey = requiredApiKey == null ? "" : requiredApiKey.strip();
    }

    static String id(HttpServletRequest request) {
        return (String) request.getAttribute(REQUEST_ID);
    }

    public boolean isApiKeyEnabled() {
        return !requiredApiKey.isEmpty();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID, id);
        response.setHeader("X-Request-ID", id);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");

        if (!allowedHosts.contains(request.getServerName().toLowerCase(Locale.ROOT))) {
            reject(response, 403, "Host is not allowed.", id);
            return;
        }
        if (request.getRequestURI().startsWith(request.getContextPath() + "/api/")) {
            response.setHeader("Cache-Control", "no-store");

            String clientKey = Optional.ofNullable(request.getRemoteAddr()).orElse("local");
            int remaining = buckets.computeIfAbsent(clientKey, k -> new Bucket(rateLimitPerMinute))
                    .tryConsume(rateLimitPerMinute);
            response.setHeader("X-RateLimit-Limit", String.valueOf(rateLimitPerMinute));
            response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, remaining)));
            if (remaining < 0) {
                response.setHeader("Retry-After", "5");
                reject(response, 429, "Rate limit exceeded. Retry shortly.", id);
                return;
            }

            if (!requiredApiKey.isEmpty() && !validApiKey(request)) {
                reject(response, 401, "Missing or invalid API key.", id);
                return;
            }

            String method = request.getMethod();
            if (("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method))
                    && !sameOrigin(request)) {
                reject(response, 403, "Cross-origin writes are blocked.", id);
                return;
            }
            if (request.getContentLengthLong() > MAX_API_BODY_BYTES) {
                reject(response, 413, "Request body exceeds 256 KB.", id);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private boolean validApiKey(HttpServletRequest request) {
        String keyHeader = request.getHeader("X-API-Key");
        if (keyHeader == null) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                keyHeader = auth.substring(7).strip();
            }
        }
        if (keyHeader == null) return false;
        return MessageDigest.isEqual(
                keyHeader.getBytes(StandardCharsets.UTF_8),
                requiredApiKey.getBytes(StandardCharsets.UTF_8));
    }

    private boolean sameOrigin(HttpServletRequest request) {
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !Set.of("same-origin", "none").contains(fetchSite)) return false;
        String origin = request.getHeader("Origin");
        if (origin == null) return true;
        try {
            URI uri = URI.create(origin);
            int port = uri.getPort() >= 0 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80;
            return request.getScheme().equals(uri.getScheme()) && request.getServerName().equalsIgnoreCase(uri.getHost())
                    && request.getServerPort() == port;
        } catch (IllegalArgumentException failure) {
            return false;
        }
    }

    private void reject(HttpServletResponse response, int code, String message, String id) throws IOException {
        response.setStatus(code);
        response.setContentType("application/json");
        json.writeValue(response.getOutputStream(), Map.of("status", code, "message", message, "requestId", id));
    }
}
