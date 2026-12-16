// nexxo-fp: 32ec1097
package app.wallet.acceptance;

import static app.wallet.acceptance.Api.ORIGIN;
import static app.wallet.acceptance.Api.handle;
import static app.wallet.acceptance.Api.inParallel;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** Design sections 5 and 7: passkeys, recovery, sessions, challenges and the Origin check, over HTTP. */
@WalletTest
@TestPropertySource(properties = {"wallet.rate-limit.enabled=false", "spring.datasource.hikari.maximum-pool-size=30"})
class AuthAcceptanceTest {
    @Value("${local.server.port}") int port;
    @Autowired TestUsers users;
    @Autowired JdbcClient jdbc;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(port);
    }

    /** A verify request that has not been sent yet, or the error the options call already gave. */
    private record Attempt(Api.Response refused, String path, Map<String, Object> body) {}

    private record Account(String handle, SoftwarePasskey passkey, String cookie, List<String> recoveryCodes) {}

    private Attempt start(String kind, Map<String, String> request, SoftwarePasskey passkey, String clientOrigin) {
        var options = api.post("/api/auth/" + kind + "/options", null, request);
        if (options.status() != 200) {
            return new Attempt(options, null, null);
        }
        var publicKey = options.json().path("publicKey");
        var credential = kind.equals("login")
                ? passkey.get(publicKey, clientOrigin)
                : passkey.create(publicKey, clientOrigin);
        return new Attempt(null, "/api/auth/" + kind + "/verify",
                Map.of("flowId", options.text("flowId"), "credential", credential));
    }

    private Api.Response finish(Attempt attempt) {
        return attempt.refused() != null ? attempt.refused() : api.post(attempt.path(), null, attempt.body());
    }

    private Account register() {
        String handle = handle("u");
        var passkey = new SoftwarePasskey();
        var response = finish(start("register", Map.of("handle", handle), passkey, ORIGIN)).expect(200);
        List<String> codes = new ArrayList<>();
        response.json().path("recoveryCodes").forEach(code -> codes.add(code.asString()));
        assertThat(response.text("handle")).isEqualTo(handle);
        return new Account(handle, passkey, response.sessionCookie(), codes);
    }

    private Attempt login(String handle, SoftwarePasskey passkey) {
        return start("login", Map.of("handle", handle), passkey, ORIGIN);
    }

    private Attempt recover(String handle, String code, SoftwarePasskey passkey) {
        return start("recover", Map.of("handle", handle, "code", code), passkey, ORIGIN);
    }

    @Test
    void signupGivesMoneyASessionAndTenCodes() {
        var account = register();

        assertThat(account.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        assertThat(api.balance(account.cookie())).isEqualTo("10000");
    }

    @Test
    void sessionCookieIsLockedDownAndOnlyItsHashIsStored() throws Exception {
        String handle = handle("u");
        var response = finish(start("register", Map.of("handle", handle), new SoftwarePasskey(), ORIGIN)).expect(200);

        var attributes = List.of(response.setSessionCookie().toLowerCase().split(";\\s*"));
        assertThat(attributes).contains("httponly", "secure", "samesite=lax", "path=/");
        assertThat(attributes).noneMatch(a -> a.startsWith("domain="));
        String token = response.sessionCookie().split("=", 2)[1];
        assertThat(java.util.Base64.getUrlDecoder().decode(token)).hasSizeGreaterThanOrEqualTo(32);
        String hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        long lifetime = jdbc.sql("SELECT round(extract(epoch FROM expires_at - now()) / 3600) FROM sessions WHERE token_hash = ?")
                .param(hash)
                .query(Long.class)
                .single();
        assertThat(lifetime).as("session lifetime in hours").isBetween(167L, 168L);
    }

    @Test
    void recoveryCodesAreStoredOnlyAsHashes() {
        var account = register();

        List<String> stored = jdbc.sql("SELECT r.code_hash FROM recovery_codes r JOIN users u ON u.id = r.user_id WHERE u.handle = ?")
                .param(account.handle())
                .query(String.class)
                .list();

        assertThat(stored).hasSize(10).doesNotContainAnyElementsOf(account.recoveryCodes());
    }

    @Test
    void passkeyLoginThenLogout() {
        var account = register();
        var response = finish(login(account.handle(), account.passkey())).expect(200);
        String cookie = response.sessionCookie();
        assertThat(cookie).isNotEqualTo(account.cookie());
        assertThat(api.balance(cookie)).isEqualTo("10000");

        api.post("/api/auth/logout", cookie, null).expect(204);

        api.get("/api/me", cookie).expectError(401, "unauthenticated");
    }

    @Test
    void reusedRegistrationChallengeIsRejected() {
        var attempt = start("register", Map.of("handle", handle("u")), new SoftwarePasskey(), ORIGIN);
        finish(attempt).expect(200);

        finish(attempt).expectError(401, "invalid_credentials");
    }

    @Test
    void reusedLoginChallengeIsRejected() {
        var account = register();
        var attempt = login(account.handle(), account.passkey());
        finish(attempt).expect(200);

        finish(attempt).expectError(401, "invalid_credentials");
    }

    @Test
    void expiredChallengeIsRejected() {
        var account = register();
        var attempt = login(account.handle(), account.passkey());
        assertThat(attempt.refused()).isNull();
        int updated = jdbc.sql("UPDATE challenges SET expires_at = now() - interval '1 second' WHERE id = ?")
                .param(UUID.fromString((String) attempt.body().get("flowId")))
                .update();
        assertThat(updated).as("challenges row whose id is the flowId").isEqualTo(1);

        finish(attempt).expectError(401, "invalid_credentials");
    }

    @Test
    void challengesLastAtMostFiveMinutes() {
        var account = register();
        var attempt = login(account.handle(), account.passkey());
        assertThat(attempt.refused()).isNull();

        long seconds = jdbc.sql("SELECT round(extract(epoch FROM expires_at - now())) FROM challenges WHERE id = ?")
                .param(UUID.fromString((String) attempt.body().get("flowId")))
                .query(Long.class)
                .single();

        assertThat(seconds).isBetween(240L, 301L);
    }

    @Test
    void loginNeedsTheRightKeyUserVerificationAndOrigin() {
        var account = register();

        finish(login(account.handle(), account.passkey().impostor())).expectError(401, "invalid_credentials");
        finish(start("login", Map.of("handle", account.handle()), account.passkey(), "https://evil.example"))
                .expectError(401, "invalid_credentials");
        account.passkey().verifiesUser = false;
        finish(login(account.handle(), account.passkey())).expectError(401, "invalid_credentials");
    }

    @Test
    void onePersonsPasskeyCannotSignInAsAnother() {
        var alice = register();
        var bob = register();

        var response = finish(login(bob.handle(), alice.passkey()));

        response.expectError(401, "invalid_credentials");
        assertThat(response.setCookies()).noneMatch(c -> c.startsWith("__Host-session="));
    }

    @Test
    void recoveryCodeWorksOnceAndReplacesThePasskey() {
        var account = register();
        String code = account.recoveryCodes().get(0);
        var replacement = new SoftwarePasskey();

        String cookie = finish(recover(account.handle(), code, replacement)).expect(200).sessionCookie();

        assertThat(api.balance(cookie)).isEqualTo("10000");
        api.get("/api/me", account.cookie()).expectError(401, "unauthenticated");
        finish(login(account.handle(), replacement)).expect(200);
        var old = finish(login(account.handle(), account.passkey()));
        assertThat(old.status()).as("login with the replaced passkey: %s", old.body()).isEqualTo(401);
        finish(recover(account.handle(), code, new SoftwarePasskey())).expectError(401, "invalid_credentials");
    }

    @Test
    void oneRecoveryCodeUsedTwiceAtOnceSucceedsOnce() {
        for (int round = 0; round < 5; round++) {
            var account = register();
            String code = account.recoveryCodes().get(0);
            // Both flows are opened before either is finished, so both passed any check made at options time.
            var attempts = List.of(
                    recover(account.handle(), code, new SoftwarePasskey()),
                    recover(account.handle(), code, new SoftwarePasskey()));
            List<Callable<Api.Response>> calls = new ArrayList<>();
            attempts.forEach(attempt -> calls.add(() -> finish(attempt)));

            var responses = inParallel(calls);

            assertThat(responses).filteredOn(r -> r.status() == 200).hasSize(1);
            assertThat(responses).filteredOn(r -> r.status() != 200).singleElement()
                    .satisfies(r -> r.expectError(401, "invalid_credentials"));
        }
    }

    @Test
    void aWrongOrSomeoneElsesRecoveryCodeIsRejected() {
        var alice = register();
        var bob = register();

        finish(recover(alice.handle(), "not-a-code", new SoftwarePasskey())).expectError(401, "invalid_credentials");
        finish(recover(alice.handle(), bob.recoveryCodes().get(0), new SoftwarePasskey()))
                .expectError(401, "invalid_credentials");
        finish(login(alice.handle(), alice.passkey())).expect(200);
    }

    @Test
    void handleIsNormalisedAndUnique() {
        var account = register();

        finish(start("register", Map.of("handle", " " + account.handle().toUpperCase() + " "), new SoftwarePasskey(), ORIGIN))
                .expectError(409, "handle_taken");
        for (String bad : List.of("ab", "a".repeat(21), "has space", "dash-ed", "")) {
            api.post("/api/auth/register/options", null, Map.of("handle", bad)).expectError(400, "invalid_input");
        }
    }

    @Test
    void expiredSessionIsUnauthenticated() {
        var user = users.create(handle("a"));
        api.get("/api/me", user.cookieHeader()).expect(200);
        jdbc.sql("UPDATE sessions SET expires_at = now() - interval '1 second' WHERE user_id = ?")
                .param(user.id())
                .update();

        api.get("/api/me", user.cookieHeader()).expectError(401, "unauthenticated");
        api.transfer(user.cookieHeader(), users.create(handle("b")).handle(), 1).expectError(401, "unauthenticated");
    }

    @Test
    void noOrUnknownSessionIsUnauthenticated() {
        for (String cookie : new String[] {null, "__Host-session=not-a-session"}) {
            api.get("/api/me", cookie).expectError(401, "unauthenticated");
            api.get("/api/transfers", cookie).expectError(401, "unauthenticated");
            api.get("/api/recipients/anyone", cookie).expectError(401, "unauthenticated");
            api.transfer(cookie, "anyone", 1).expectError(401, "unauthenticated");
        }
    }

    @Test
    void wrongOrMissingOriginIsForbidden() {
        var a = users.create(handle("a"));
        var b = users.create(handle("b"));
        var body = Map.of("to", b.handle(), "amount", "100");

        for (String origin : new String[] {
            null, "null", "https://evil.example", "http://localhost:8081", "https://localhost:8080", ORIGIN + ".evil.example"
        }) {
            var headers = Map.of("Idempotency-Key", UUID.randomUUID().toString());
            api.post("/api/transfers", a.cookieHeader(), body, origin, headers).expectError(403, "forbidden_origin");
            api.post("/api/auth/logout", a.cookieHeader(), null, origin, Map.of()).expectError(403, "forbidden_origin");
            api.post("/api/auth/register/options", null, Map.of("handle", handle("o")), origin, Map.of())
                    .expectError(403, "forbidden_origin");
        }

        assertThat(api.balance(a.cookieHeader())).isEqualTo("10000"); // still signed in, nothing moved
    }
}
