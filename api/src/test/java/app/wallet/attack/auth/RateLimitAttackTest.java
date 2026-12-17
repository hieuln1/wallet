// nexxo-fp: 58f416df
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * Attacks on the rate limits, which are on here. The forwarded-header tests are the ones that fail today.
 * Requests come from 127.0.0.1, which Tomcat's remote-IP handling treats as a trusted proxy by default; a published
 * Docker port (compose.yaml) reaches the app from the bridge gateway, which it treats the same way.
 */
@WalletTest
@TestPropertySource(properties = "wallet.rate-limit.enabled=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RateLimitAttackTest extends AttackBase {
    private Http.Reply loginOptionsFrom(String forwardedFor) {
        var extra = new LinkedHashMap<String, String>();
        if (forwardedFor != null) {
            extra.put("X-Forwarded-For", forwardedFor);
        }
        return http.post("/api/auth/login/options", Map.of("handle", newHandle()), extra);
    }

    @Test
    void forgedXForwardedForBypassesTheAuthRateLimit() {
        var statuses = new ArrayList<Integer>();
        for (int i = 0; i < 40; i++) {
            statuses.add(loginOptionsFrom("198.51.100." + (i + 1)).status());
        }

        assertThat(statuses.stream().filter(s -> s == 429).count())
                .as("429s among 40 sign-in attempts from one client, each with a different X-Forwarded-For")
                .isGreaterThanOrEqualTo(30);
    }

    @Test
    void forgedXForwardedForCanUseUpAnotherClientsBucket() {
        for (int i = 0; i < 10; i++) {
            loginOptionsFrom("203.0.113.9"); // the attacker speaks as 203.0.113.9
        }

        // Someone who really is 203.0.113.9 (a proxy would put this in the header) is refused.
        assertThat(loginOptionsFrom("203.0.113.9").status()).as("the other client's first request").isEqualTo(200);
    }

    @Test
    void theAuthLimitIsSharedByAllSixRoutesAndSparesLogout() {
        var routes = List.of("register/options", "register/verify", "login/options", "login/verify", "recover/options", "recover/verify");
        for (int i = 0; i < 10; i++) {
            assertThat(http.post("/api/auth/" + routes.get(i % 6), Map.of()).status()).isNotEqualTo(429);
        }

        for (String route : routes) {
            var reply = http.post("/api/auth/" + route, Map.of("handle", newHandle()));
            assertThat(reply.status()).as(route).isEqualTo(429);
            assertThat(reply.errorCode()).isEqualTo("rate_limited");
        }
        assertThat(http.post("/api/auth/logout", null).status()).isEqualTo(204);
    }

    @Test
    void guessingRecoveryCodesIsLimited() {
        for (int i = 0; i < 10; i++) {
            recoverOptions(newHandle(), "00000000-00000000-00000000-0000000" + (i % 10));
        }

        assertThat(recoverOptions(newHandle(), "00000000-00000000-00000000-00000000").status()).isEqualTo(429);
    }

    @Test
    void pathTricksDoNotReachAnAuthRouteOutsideTheLimit() {
        for (int i = 0; i < 10; i++) {
            loginOptionsFrom(null);
        }
        List<String> paths = List.of("/api/%61uth/login/options", "/api/auth/login/options/", "/api/auth//login/options",
                "/api/auth/./login/options", "/api/auth/x/../login/options", "//api/auth/login/options",
                "/API/auth/login/options", "/api/auth/login/options;x=1", "/api/auth/login/options%2f",
                "/api/auth/login%2foptions", "/api/auth/login/options.json", "/api/auth/LOGIN/options");

        for (String path : paths) {
            var reply = http.post(path, Map.of("handle", newHandle()));
            assertThat(reply.status()).as(path).isNotEqualTo(200);
            assertThat(reply.body().has("flowId")).as(path).isFalse();
        }
    }

    @Test
    void transfersAreLimitedPerUserAcrossSessionsAndPathTricks() {
        var alice = register(newHandle());
        // register() used part of the auth bucket only; this is about the transfer bucket.
        var second = login(alice.handle(), alice.key());
        for (int i = 0; i < 30; i++) {
            assertThat(http.post("/api/transfers", Map.of(), alice.cookie()).status()).isNotEqualTo(429);
        }

        assertThat(http.post("/api/transfers", Map.of(), alice.cookie()).errorCode()).isEqualTo("rate_limited");
        assertThat(http.post("/api/transfers", Map.of(), second.cookie()).errorCode()).isEqualTo("rate_limited");
        for (String path : List.of("/api/transfers/", "/api/%74ransfers", "/api/transfers;x=1", "/api//transfers")) {
            assertThat(http.post(path, Map.of(), alice.cookie()).status()).as(path).isNotEqualTo(200).isNotEqualTo(201);
        }
    }
}
