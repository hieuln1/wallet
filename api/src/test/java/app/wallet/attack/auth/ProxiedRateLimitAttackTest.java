// nexxo-fp: 8e1a823e
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * The rate limit behind one trusted proxy (Cloud Run), which appends the caller's real address to X-Forwarded-For.
 * Whatever the caller wrote before that entry is the caller's own and must not matter.
 */
@WalletTest
@TestPropertySource(properties = {"wallet.rate-limit.enabled=true", "wallet.rate-limit.proxy-hops=1"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ProxiedRateLimitAttackTest extends AttackBase {
    private Http.Reply loginOptionsVia(String forwardedFor) {
        return http.post("/api/auth/login/options", Map.of("handle", newHandle()), Map.of("X-Forwarded-For", forwardedFor));
    }

    @Test
    void entriesBeforeTheProxysOwnDoNotChooseTheBucket() {
        var statuses = new ArrayList<Integer>();
        for (int i = 0; i < 40; i++) {
            statuses.add(loginOptionsVia("10.9.8." + i + ", 198.51.100.1").status());
        }

        assertThat(statuses.stream().filter(s -> s == 429).count()).isEqualTo(30);
    }

    @Test
    void oneClientCannotUseUpAnotherClientsBucket() {
        for (int i = 0; i < 10; i++) {
            loginOptionsVia("203.0.113.9, 198.51.100.1"); // the attacker claims to be 203.0.113.9
        }

        assertThat(loginOptionsVia("198.51.100.1").status()).as("the attacker's own next request").isEqualTo(429);
        assertThat(loginOptionsVia("x, 203.0.113.9").status()).as("the real 203.0.113.9").isEqualTo(200);
    }

    @Test
    void aHeaderWithoutTheProxyEntryFallsBackToTheSocketAddress() {
        for (int i = 0; i < 10; i++) {
            http.post("/api/auth/login/options", Map.of("handle", newHandle()));
        }

        assertThat(http.post("/api/auth/login/options", Map.of("handle", newHandle())).status()).isEqualTo(429);
    }
}
