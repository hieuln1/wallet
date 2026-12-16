// nexxo-fp: bd7eb3e6
package app.wallet.acceptance;

import static app.wallet.acceptance.Api.handle;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.TestPropertySource;

/** Plan, Task B: 10 auth calls a minute per IP, 30 transfers a minute per user. */
@WalletTest
@TestPropertySource(properties = "wallet.rate-limit.enabled=true")
class RateLimitAcceptanceTest {
    @Value("${local.server.port}") int port;
    @Autowired TestUsers users;

    @Test
    void eleventhAuthCallIsRefused() {
        var api = new Api(port);
        for (int i = 1; i <= 10; i++) {
            api.post("/api/auth/login/options", null, Map.of("handle", handle("x")));
        }

        api.post("/api/auth/login/options", null, Map.of("handle", handle("x"))).expectError(429, "rate_limited");
    }

    @Test
    void thirtyFirstTransferIsRefusedForThatUserOnly() {
        var api = new Api(port);
        var a = users.create(handle("a"));
        var b = users.create(handle("b"));
        for (int i = 1; i <= 30; i++) {
            api.transfer(a.cookieHeader(), b.handle(), 1).expect(200);
        }

        api.transfer(a.cookieHeader(), b.handle(), 1).expectError(429, "rate_limited");

        api.transfer(b.cookieHeader(), a.handle(), 1).expect(200);
        assertThat(api.balance(a.cookieHeader())).isEqualTo("9971");
    }
}
