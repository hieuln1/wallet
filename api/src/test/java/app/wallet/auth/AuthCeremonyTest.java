// nexxo-fp: 3067617a
package app.wallet.auth;

import static app.wallet.auth.Api.answer;
import static app.wallet.auth.Api.attest;
import static app.wallet.auth.Api.newHandle;
import static app.wallet.auth.Api.sign;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@WalletTest
@Import(WhoAmI.class)
class AuthCeremonyTest {
    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    Api api;

    @BeforeEach
    void client() {
        api = new Api(port);
    }

    private static void assertInvalidCredentials(Api.Reply reply) {
        assertThat(reply.status()).isEqualTo(401);
        assertThat(reply.errorCode()).isEqualTo("invalid_credentials");
        assertThat(reply.cookie()).isNull();
    }

    private long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    private UUID userId(String handle) {
        return jdbc.sql("SELECT id FROM users WHERE handle = ?").param(handle).query(UUID.class).single();
    }

    @Test
    void registerThenLogin() {
        String handle = newHandle();

        var account = api.register(handle);

        assertThat(account.handle()).isEqualTo(handle);
        assertThat(account.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        assertThat(api.get("/api/test/whoami", account.cookie()).body().path("handle").asString()).isEqualTo(handle);

        var login = api.login(handle, account.key());

        assertThat(login.status()).isEqualTo(200);
        assertThat(login.body().path("handle").asString()).isEqualTo(handle);
        assertThat(login.cookie()).isNotNull().isNotEqualTo(account.cookie());
        var whoami = api.get("/api/test/whoami", login.cookie());
        assertThat(whoami.body().path("id").asString()).isEqualTo(userId(handle).toString());
        assertThat(count("SELECT signature_count FROM passkeys WHERE user_id = ?", userId(handle))).isEqualTo(1);
        assertThat(jdbc.sql("SELECT action FROM audit_events WHERE user_id = ? ORDER BY id")
                        .param(userId(handle)).query(String.class).list())
                .containsExactly("register", "welcome_grant", "login");
    }

    @Test
    void sessionCookieIsHostOnlyAndOnlyItsHashIsStored() throws Exception {
        var handle = newHandle();
        var key = new SoftAuthenticator();
        var reply = api.post("/api/auth/register/verify", attest(api.registerOptions(handle), key));

        assertThat(reply.setCookies()).singleElement().asString()
                .startsWith("__Host-session=")
                .contains("Path=/", "Max-Age=604800", "Secure", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Domain");
        String token = reply.cookie().substring("__Host-session=".length());
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(jdbc.sql("SELECT token_hash FROM sessions WHERE user_id = ?").param(userId(handle))
                        .query(String.class).single())
                .isEqualTo(sha256(token));
    }

    @Test
    void optionsAreInTheStandardJsonFormAndRequireUserVerification() {
        var handle = newHandle();

        var create = api.registerOptions(handle).body().path("publicKey");
        api.register(handle);
        var request = api.loginOptions(handle).body().path("publicKey");

        assertThat(create.path("authenticatorSelection").path("userVerification").asString()).isEqualTo("required");
        assertThat(create.path("user").path("name").asString()).isEqualTo(handle);
        assertThat(request.path("userVerification").asString()).isEqualTo("required");
        assertThat(request.path("allowCredentials").size()).isEqualTo(1);
    }

    @Test
    void handleIsNormalisedAndUnique() {
        String handle = newHandle();
        var account = api.register("  " + handle.toUpperCase() + " ");
        assertThat(account.handle()).isEqualTo(handle);

        var again = api.registerOptions(" " + handle + " ");

        assertThat(again.status()).isEqualTo(409);
        assertThat(again.errorCode()).isEqualTo("handle_taken");
    }

    @Test
    void handleTakenBetweenOptionsAndVerify() {
        String handle = newHandle();
        var slow = api.registerOptions(handle);
        api.register(handle);

        var reply = api.post("/api/auth/register/verify", attest(slow, new SoftAuthenticator()));

        assertThat(reply.status()).isEqualTo(409);
        assertThat(reply.errorCode()).isEqualTo("handle_taken");
    }

    @Test
    void invalidHandleIsRejected() {
        for (String handle : new String[] {"ab", "a".repeat(21), "al ice", "ålice", ""}) {
            var reply = api.registerOptions(handle);
            assertThat(reply.status()).as(handle).isEqualTo(400);
            assertThat(reply.errorCode()).as(handle).isEqualTo("invalid_input");
        }
        assertThat(api.post("/api/auth/register/options", Map.of()).errorCode()).isEqualTo("invalid_input");
        assertThat(api.post("/api/auth/register/verify", Map.of()).errorCode()).isEqualTo("invalid_input");
    }

    @Test
    void reusedChallengeIsRejected() {
        String handle = newHandle();
        var key = new SoftAuthenticator();
        var registration = attest(api.registerOptions(handle), key);
        assertThat(api.post("/api/auth/register/verify", registration).status()).isEqualTo(200);
        assertInvalidCredentials(api.post("/api/auth/register/verify", registration));

        var assertion = sign(api.loginOptions(handle), key);
        assertThat(api.post("/api/auth/login/verify", assertion).status()).isEqualTo(200);
        assertInvalidCredentials(api.post("/api/auth/login/verify", assertion));
    }

    @Test
    void failedAttemptUsesUpTheChallenge() {
        String handle = newHandle();
        var account = api.register(handle);
        var options = api.loginOptions(handle);
        account.key().origin = "https://evil.example";
        assertInvalidCredentials(api.post("/api/auth/login/verify", sign(options, account.key())));

        account.key().origin = Api.ORIGIN;

        assertInvalidCredentials(api.post("/api/auth/login/verify", sign(options, account.key())));
    }

    @Test
    void expiredChallengeIsRejected() {
        String handle = newHandle();
        var account = api.register(handle);
        var options = api.loginOptions(handle);
        var flowId = UUID.fromString(options.body().path("flowId").asString());
        assertThat(count("SELECT count(*) FROM challenges WHERE id = ? "
                        + "AND expires_at BETWEEN now() + interval '4 minutes' AND now() + interval '5 minutes'", flowId))
                .isEqualTo(1);
        jdbc.sql("UPDATE challenges SET expires_at = now() - interval '1 second' WHERE id = ?").param(flowId).update();

        assertInvalidCredentials(api.post("/api/auth/login/verify", sign(options, account.key())));
    }

    @Test
    void challengeOfAnotherFlowIsRejected() {
        String handle = newHandle();
        var account = api.register(handle);
        var registerOptions = api.registerOptions(newHandle());

        var reply = api.post("/api/auth/recover/verify", attest(registerOptions, new SoftAuthenticator()));

        assertInvalidCredentials(reply);
        assertInvalidCredentials(api.post("/api/auth/login/verify",
                answer(registerOptions, account.key().get("AAAA", "localhost"))));
    }

    @Test
    void userVerificationIsRequired() {
        String handle = newHandle();
        var unverified = new SoftAuthenticator();
        unverified.verifiesUser = false;
        assertInvalidCredentials(api.post("/api/auth/register/verify", attest(api.registerOptions(handle), unverified)));

        var account = api.register(handle);
        account.key().verifiesUser = false;

        assertInvalidCredentials(api.login(handle, account.key()));
    }

    @Test
    void anotherUsersPasskeyCannotSignIn() {
        var alice = api.register(newHandle());
        var mallory = api.register(newHandle());

        assertInvalidCredentials(api.login(alice.handle(), mallory.key()));
        assertInvalidCredentials(api.login(newHandle(), mallory.key()));
    }

    @Test
    void malformedCredentialIsRejected() {
        String handle = newHandle();
        api.register(handle);

        assertInvalidCredentials(api.post("/api/auth/login/verify", answer(api.loginOptions(handle), Map.of("id", "x"))));
        assertInvalidCredentials(api.post("/api/auth/register/verify",
                answer(api.registerOptions(newHandle()), Map.of())));
    }

    @Test
    void recoveryCodeWorksOnce() throws Exception {
        String handle = newHandle();
        var account = api.register(handle);
        String code = account.recoveryCodes().getFirst();
        assertThat(code).matches("[0-9a-f]{8}(-[0-9a-f]{8}){3}");
        assertThat(jdbc.sql("SELECT code_hash FROM recovery_codes WHERE user_id = ?").param(userId(handle))
                        .query(String.class).list())
                .hasSize(10)
                .contains(sha256(code.replace("-", "")))
                .doesNotContain(code, code.replace("-", ""));

        var newKey = new SoftAuthenticator();
        var options = api.recoverOptions(handle, " " + code.toUpperCase() + " ");
        assertThat(options.status()).isEqualTo(200);
        var recovered = api.post("/api/auth/recover/verify", attest(options, newKey));

        assertThat(recovered.status()).isEqualTo(200);
        assertThat(recovered.body().path("handle").asString()).isEqualTo(handle);
        assertThat(recovered.cookie()).isNotNull();
        assertInvalidCredentials(api.recoverOptions(handle, code));
        assertThat(api.login(handle, newKey).status()).isEqualTo(200);
    }

    @Test
    void recoveryRemovesOldPasskeysAndSessions() {
        String handle = newHandle();
        var account = api.register(handle);
        var options = api.recoverOptions(handle, account.recoveryCodes().get(1));
        // The browser would refuse a new passkey on a device that still holds an excluded one.
        assertThat(options.body().path("publicKey").path("excludeCredentials").size()).isZero();

        var recovered = api.post("/api/auth/recover/verify", attest(options, new SoftAuthenticator()));

        assertThat(api.get("/api/test/whoami", account.cookie()).status()).isEqualTo(401);
        assertThat(api.get("/api/test/whoami", recovered.cookie()).status()).isEqualTo(200);
        assertInvalidCredentials(api.login(handle, account.key()));
        assertThat(count("SELECT count(*) FROM passkeys WHERE user_id = ?", userId(handle))).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_events WHERE user_id = ? AND action = 'recover'", userId(handle)))
                .isEqualTo(1);
    }

    @Test
    void oneCodeCannotRecoverTwice() {
        String handle = newHandle();
        var account = api.register(handle);
        String code = account.recoveryCodes().getFirst();
        var first = api.recoverOptions(handle, code);
        var second = api.recoverOptions(handle, code);

        assertThat(api.post("/api/auth/recover/verify", attest(first, new SoftAuthenticator())).status())
                .isEqualTo(200);

        assertInvalidCredentials(api.post("/api/auth/recover/verify", attest(second, new SoftAuthenticator())));
        assertThat(count("SELECT count(*) FROM passkeys WHERE user_id = ?", userId(handle))).isEqualTo(1);
    }

    @Test
    void recoveryCodeOfAnotherUserIsRejected() {
        var alice = api.register(newHandle());
        var mallory = api.register(newHandle());

        assertInvalidCredentials(api.recoverOptions(alice.handle(), mallory.recoveryCodes().getFirst()));
        assertInvalidCredentials(api.recoverOptions(newHandle(), mallory.recoveryCodes().getFirst()));
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes()));
    }
}
