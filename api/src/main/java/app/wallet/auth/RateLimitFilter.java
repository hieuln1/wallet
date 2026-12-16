// nexxo-fp: 9b80daff
package app.wallet.auth;

import app.wallet.common.CurrentUser;
import app.wallet.common.ErrorCode;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Auth calls: 10 a minute per client address. Transfers: 30 a minute per user.
 * Buckets live in this process's memory, so the limits hold for a single instance.
 */
class RateLimitFilter extends OncePerRequestFilter {
    private static final String AUTH = "auth:";
    private static final String TRANSFER = "transfer:";
    private static final int AUTH_PER_MINUTE = 10;
    private static final int TRANSFERS_PER_MINUTE = 30;
    private static final int MAX_IDLE_BUCKETS = 10_000;

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final ErrorWriter errors;

    RateLimitFilter(ErrorWriter errors) {
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equals(request.getMethod()) && !allowed(request)) {
            errors.write(response, ErrorCode.RATE_LIMITED, "Too many requests, try again in a minute");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean allowed(HttpServletRequest request) {
        // The decoded path, the one Spring MVC routes on: /api/%61uth must not slip through.
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        // Signing out is never refused: a session must always be closable.
        if (path.startsWith("/api/auth/") && !path.equals("/api/auth/logout")) {
            return take(AUTH + request.getRemoteAddr());
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (path.equals("/api/transfers") && authentication != null
                && authentication.getPrincipal() instanceof CurrentUser user) {
            return take(TRANSFER + user.id());
        }
        return true;
    }

    private static int capacity(String key) {
        return key.startsWith(AUTH) ? AUTH_PER_MINUTE : TRANSFERS_PER_MINUTE;
    }

    private boolean take(String key) {
        if (buckets.size() > MAX_IDLE_BUCKETS) {
            // A full bucket behaves like a new one, so dropping it changes nothing.
            buckets.entrySet().removeIf(e -> e.getValue().getAvailableTokens() >= capacity(e.getKey()));
        }
        return buckets
                .computeIfAbsent(key, k -> Bucket.builder()
                        .addLimit(limit -> limit.capacity(capacity(k)).refillGreedy(capacity(k), Duration.ofMinutes(1)))
                        .build())
                .tryConsume(1);
    }
}
