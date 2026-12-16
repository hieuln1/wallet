// nexxo-fp: 116e0e30
package app.wallet.auth;

import static app.wallet.auth.Api.attest;
import static app.wallet.auth.Api.newHandle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import app.wallet.common.WelcomeGrant;
import app.wallet.support.WalletTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@WalletTest
class SignupRollbackTest {
    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    @MockitoBean WelcomeGrant welcome;

    @Test
    void failedGrantRollsBackSignup() {
        doThrow(new IllegalStateException("grant failed")).when(welcome).grantWelcome(any());
        var api = new Api(port);
        String handle = newHandle();
        long before = rows();

        var reply = api.post("/api/auth/register/verify",
                attest(api.registerOptions(handle), new SoftAuthenticator()));

        assertThat(reply.status()).isEqualTo(500);
        assertThat(reply.cookie()).isNull();
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE handle = ?").param(handle).query(Long.class).single())
                .isZero();
        assertThat(rows()).isEqualTo(before);
    }

    private long rows() {
        return jdbc.sql("SELECT (SELECT count(*) FROM passkeys) + (SELECT count(*) FROM recovery_codes) "
                        + "+ (SELECT count(*) FROM sessions) + (SELECT count(*) FROM audit_events)")
                .query(Long.class)
                .single();
    }
}
