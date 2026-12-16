// nexxo-fp: 8fdfa94b
package app.wallet.auth;

import static app.wallet.auth.Api.newHandle;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

@WalletTest
@TestPropertySource(properties = "wallet.rate-limit.enabled=true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // fresh buckets
class RateLimitTest {
    @LocalServerPort int port;
    @Autowired TestUsers users;

    @Test
    void eleventhAuthCallIsRateLimited() {
        var api = new Api(port);
        for (int i = 0; i < 10; i++) {
            assertThat(api.loginOptions(newHandle()).status()).isEqualTo(200);
        }

        var reply = api.registerOptions(newHandle());

        assertThat(reply.status()).isEqualTo(429);
        assertThat(reply.errorCode()).isEqualTo("rate_limited");
        // signing out must never be refused
        assertThat(api.post("/api/auth/logout", null).status()).isEqualTo(204);
    }

    @Test
    void percentEncodedPathDoesNotEscapeTheLimit() {
        var api = new Api(port);
        for (int i = 0; i < 10; i++) {
            api.loginOptions(newHandle());
        }

        var reply = api.post("/api/%61uth/login/options", Map.of("handle", newHandle()));

        assertThat(reply.status()).isEqualTo(429);
    }

    @Test
    void transfersAreLimitedPerUser() {
        var api = new Api(port);
        var alice = users.create(newHandle());
        var bob = users.create(newHandle());
        for (int i = 0; i < 30; i++) {
            assertThat(api.post("/api/transfers", Map.of(), alice.cookieHeader()).status()).isNotEqualTo(429);
        }

        assertThat(api.post("/api/transfers", Map.of(), alice.cookieHeader()).errorCode()).isEqualTo("rate_limited");
        assertThat(api.post("/api/transfers", Map.of(), bob.cookieHeader()).status()).isNotEqualTo(429);
        assertThat(api.get("/api/transfers", alice.cookieHeader()).status()).isNotEqualTo(429);
    }
}
