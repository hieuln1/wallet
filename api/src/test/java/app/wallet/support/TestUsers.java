// nexxo-fp: f0d24654
package app.wallet.support;

import app.wallet.common.WelcomeGrant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Creates a signed-in user without going through WebAuthn. */
@TestComponent
public class TestUsers {
    public record TestUser(UUID id, String handle, String cookie) {
        /** Value for the Cookie request header. */
        public String cookieHeader() {
            return "__Host-session=" + cookie;
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final WelcomeGrant welcome;
    private final SecureRandom random = new SecureRandom();

    TestUsers(JdbcClient jdbc, TransactionTemplate tx, WelcomeGrant welcome) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.welcome = welcome;
    }

    public TestUser create(String handle) {
        UUID id = UUID.randomUUID();
        byte[] token = new byte[32];
        random.nextBytes(token);
        String cookie = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        tx.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO users (id, handle) VALUES (?, ?)").params(id, handle).update();
            jdbc.sql("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, now() + interval '7 days')")
                    .params(sha256(cookie), id)
                    .update();
            welcome.grantWelcome(id);
        });
        return new TestUser(id, handle, cookie);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
