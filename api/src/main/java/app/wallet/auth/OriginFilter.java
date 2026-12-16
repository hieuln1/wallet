// nexxo-fp: aa141f0e
package app.wallet.auth;

import app.wallet.common.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/** CSRF protection: a request that can change state must come from our own origin. */
class OriginFilter extends OncePerRequestFilter {
    private static final Set<String> READ_ONLY = Set.of("GET", "HEAD", "OPTIONS");

    private final String origin;
    private final ErrorWriter errors;

    OriginFilter(String origin, ErrorWriter errors) {
        this.origin = origin;
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!READ_ONLY.contains(request.getMethod()) && !origin.equals(request.getHeader("Origin"))) {
            errors.write(response, ErrorCode.FORBIDDEN_ORIGIN, "Request from another origin");
            return;
        }
        chain.doFilter(request, response);
    }
}
