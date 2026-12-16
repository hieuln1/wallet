// nexxo-fp: f730d112
package app.wallet.auth;

import app.wallet.common.CurrentUser;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** Server-side sessions. The cookie holds 256 random bits; the database holds only their hash. */
@Component
class Sessions {
    private static final String COOKIE = "__Host-session";
    private static final Duration LIFETIME = Duration.ofDays(7);

    private final AuthMapper mapper;

    Sessions(AuthMapper mapper) {
        this.mapper = mapper;
    }

    /** Returns the token to put in the cookie. */
    String create(UUID userId) {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(Secrets.random(32));
        mapper.insertSession(Secrets.sha256(token), userId, LIFETIME.toSeconds());
        return token;
    }

    Optional<CurrentUser> find(HttpServletRequest request) {
        return token(request).map(token -> mapper.findSessionUser(Secrets.sha256(token)));
    }

    /** Ends the session and returns whose it was. */
    Optional<UUID> delete(HttpServletRequest request) {
        return token(request).map(token -> mapper.deleteSession(Secrets.sha256(token)));
    }

    ResponseCookie cookie(String token) {
        return cookie(token, LIFETIME);
    }

    ResponseCookie expiredCookie() {
        return cookie("", Duration.ZERO);
    }

    private static ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(maxAge)
                .build();
    }

    private static Optional<String> token(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        return Arrays.stream(cookies)
                .filter(c -> c.getName().equals(COOKIE))
                .map(Cookie::getValue)
                .findFirst();
    }
}
