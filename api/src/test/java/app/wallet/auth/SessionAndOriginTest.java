// nexxo-fp: b28850fa
package app.wallet.auth;

import static app.wallet.auth.Api.newHandle;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

@WalletTest
@Import(WhoAmI.class)
class SessionAndOriginTest {
    @LocalServerPort int port;
    @Autowired TestUsers users;
    @Autowired JdbcClient jdbc;
    @Autowired ApplicationContext context;
    Api api;

    @BeforeEach
    void client() {
        api = new Api(port);
    }

    private static void assertUnauthenticated(Api.Reply reply) {
        assertThat(reply.status()).isEqualTo(401);
        assertThat(reply.errorCode()).isEqualTo("unauthenticated");
    }

    @Test
    void noSessionIsUnauthenticated() {
        assertUnauthenticated(api.get("/api/test/whoami", null));
        assertUnauthenticated(api.get("/api/me", null));
        assertUnauthenticated(api.get("/api/test/whoami", "__Host-session=made-up"));
        assertUnauthenticated(api.post("/api/transfers", Map.of()));
    }

    @Test
    void testUserSessionIsAccepted() {
        var user = users.create(newHandle());

        var reply = api.get("/api/test/whoami", user.cookieHeader());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body().path("id").asString()).isEqualTo(user.id().toString());
        assertThat(reply.setCookies()).isEmpty();
    }

    @Test
    void expiredSessionIsUnauthenticated() {
        var user = users.create(newHandle());
        jdbc.sql("UPDATE sessions SET expires_at = now() - interval '1 second' WHERE user_id = ?")
                .param(user.id()).update();

        assertUnauthenticated(api.get("/api/test/whoami", user.cookieHeader()));
    }

    @Test
    void logoutEndsSession() {
        var user = users.create(newHandle());

        var reply = api.post("/api/auth/logout", null, user.cookieHeader());

        assertThat(reply.status()).isEqualTo(204);
        assertThat(reply.setCookies()).singleElement().asString()
                .startsWith("__Host-session=;")
                .contains("Max-Age=0", "Path=/", "Secure");
        assertUnauthenticated(api.get("/api/test/whoami", user.cookieHeader()));
        assertThat(jdbc.sql("SELECT action FROM audit_events WHERE user_id = ?").param(user.id())
                        .query(String.class).list())
                .contains("logout");
    }

    @Test
    void logoutWithoutASessionStillSucceeds() {
        assertThat(api.post("/api/auth/logout", null).status()).isEqualTo(204);
    }

    @Test
    void wrongOrMissingOriginIsForbidden() {
        var user = users.create(newHandle());
        for (String origin : new String[] {null, "null", "https://evil.example", "http://localhost:8081",
                "http://localhost:8080.evil.example"}) {
            for (String path : new String[] {"/api/auth/logout", "/api/auth/register/options", "/api/transfers"}) {
                var reply = api.post(path, Map.of("handle", newHandle()), user.cookieHeader(), origin);
                assertThat(reply.status()).as("%s %s", path, origin).isEqualTo(403);
                assertThat(reply.errorCode()).as("%s %s", path, origin).isEqualTo("forbidden_origin");
            }
        }
        assertThat(api.get("/api/test/whoami", user.cookieHeader()).status()).isEqualTo(200);
    }

    @Test
    void healthStaysOpen() {
        assertThat(api.get("/actuator/health", null).status()).isEqualTo(200);
    }

    @Test
    void noDefaultPasswordUser() {
        assertThat(context.getBeansOfType(InMemoryUserDetailsManager.class)).isEmpty();
    }
}
