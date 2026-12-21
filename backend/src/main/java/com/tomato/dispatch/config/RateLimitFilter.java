package com.tomato.dispatch.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.common.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final long WINDOW_SECONDS = 60;

    private final TomatoProperties properties;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, WindowBucket> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(TomatoProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!properties.getRateLimit().isEnabled()) {
            return true;
        }
        String path = request.getRequestURI();
        return path.startsWith("/docs")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/actuator")
                || path.startsWith("/h2-console")
                || path.startsWith("/api/payments/webhook")
                || path.startsWith("/api/eval/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean isLocation = path.endsWith("/location");
        int limit = isLocation
                ? properties.getRateLimit().getLocationRequestsPerMinute()
                : properties.getRateLimit().getDefaultRequestsPerMinute();

        String clientKey = resolveClientKey(request) + ":" + (isLocation ? "loc" : "api");
        long nowEpochSec = Instant.now().getEpochSecond();
        long window = nowEpochSec / WINDOW_SECONDS;

        WindowBucket bucket = buckets.compute(clientKey, (k, existing) -> {
            if (existing == null || existing.window != window) {
                return new WindowBucket(window);
            }
            return existing;
        });

        int count = bucket.count.incrementAndGet();
        int remaining = Math.max(0, limit - count);
        response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

        if (count > limit) {
            long retryAfter = WINDOW_SECONDS - (nowEpochSec % WINDOW_SECONDS);
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiError body = ApiError.of("RATE_LIMITED", "Too many requests; please retry shortly", path);
            objectMapper.writeValue(response.getOutputStream(), body);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private String resolveClientKey(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ") && auth.length() > 24) {
            return Integer.toHexString(auth.hashCode());
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private static final class WindowBucket {
        final long window;
        final AtomicInteger count = new AtomicInteger(0);

        WindowBucket(long window) {
            this.window = window;
        }
    }
}
