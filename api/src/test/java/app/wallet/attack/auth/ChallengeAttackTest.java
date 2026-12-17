// nexxo-fp: d4a74fa2
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Attacks on single-use, expiring, flow-bound challenges. All of these are expected to hold. */
@WalletTest
class ChallengeAttackTest extends AttackBase {
    @Test
    void concurrentUseOfOneLoginChallengeSucceedsOnlyOnce() {
        var alice = register(newHandle());
        var assertion = sign(loginOptions(alice.handle()), alice.key());

        List<Callable<Http.Reply>> tasks = IntStream.range(0, 8)
                .<Callable<Http.Reply>>mapToObj(i -> () -> http.post("/api/auth/login/verify", assertion))
                .toList();
        var replies = together(tasks);

        assertThat(replies.stream().filter(r -> r.status() == 200)).hasSize(1);
        assertThat(replies.stream().filter(r -> r.status() != 200)).allSatisfy(r -> assertInvalidCredentials(r));
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", alice.id())).isEqualTo(2); // signup + one login
    }

    @Test
    void concurrentUseOfOneRegisterChallengeCreatesOneUser() {
        String handle = newHandle();
        var registration = attest(registerOptions(handle), new AttackKey());

        List<Callable<Http.Reply>> tasks = IntStream.range(0, 8)
                .<Callable<Http.Reply>>mapToObj(i -> () -> http.post("/api/auth/register/verify", registration))
                .toList();
        var replies = together(tasks);

        assertThat(replies.stream().filter(r -> r.status() == 200)).hasSize(1);
        assertThat(count("SELECT count(*) FROM users WHERE handle = ?", handle)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_events WHERE user_id = ? AND action = 'welcome_grant'", userId(handle)))
                .isEqualTo(1);
    }

    @Test
    void aChallengeOfOneFlowCannotFinishAnotherFlow() {
        var victim = register(newHandle());
        String fresh = newHandle();
        var registerOptions = registerOptions(fresh);
        var loginOptions = loginOptions(victim.handle());
        var recoverOptions = recoverOptions(victim.handle(), victim.codes().getFirst());

        // Every (options, endpoint) pair except the right one, answered with both kinds of credential.
        record Case(String name, Http.Reply options, String wrongEndpoint) {}
        var cases = List.of(
                new Case("register->login", registerOptions, "/api/auth/login/verify"),
                new Case("register->recover", registerOptions, "/api/auth/recover/verify"),
                new Case("login->register", loginOptions, "/api/auth/register/verify"),
                new Case("login->recover", loginOptions, "/api/auth/recover/verify"),
                new Case("recover->register", recoverOptions, "/api/auth/register/verify"),
                new Case("recover->login", recoverOptions, "/api/auth/login/verify"));
        for (var c : cases) {
            var pk = publicKey(c.options());
            var attacker = new AttackKey();
            String challenge = pk.path("challenge").asString();
            String userId = pk.path("user").path("id").asString("AAAAAAAAAAAAAAAAAAAAAA");
            assertInvalidCredentials(http.post(c.wrongEndpoint(), answer(c.options(), attacker.create(challenge, "localhost", userId))));
            assertInvalidCredentials(http.post(c.wrongEndpoint(), answer(c.options(), victim.key().get(challenge, "localhost"))));
        }

        assertThat(count("SELECT count(*) FROM users WHERE handle = ?", fresh)).isZero();
        assertThat(count("SELECT count(*) FROM passkeys WHERE user_id = ?", victim.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", victim.id())).isZero();
    }

    @Test
    void aLoginChallengeForOneHandleCannotSignInAnother() {
        var alice = register(newHandle());
        var bob = register(newHandle());
        var forBob = loginOptions(bob.handle());

        // Alice answers Bob's challenge with her own passkey, with and without claiming Bob's user handle.
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(forBob, alice.key())));
        alice.key().userHandleOverride = AttackKey.decode(AttackKey.encode(bob.key().userHandle));
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(loginOptions(bob.handle()), alice.key())));
        // A challenge for a handle nobody owns is no use to anyone.
        alice.key().userHandleOverride = null;
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(loginOptions(newHandle()), alice.key())));
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", bob.id())).isEqualTo(1);
    }

    @Test
    void aRegisterChallengeCannotBeBoundToAnotherHandleOrFlow() {
        String first = newHandle();
        String second = newHandle();
        var optionsFirst = registerOptions(first);
        var optionsSecond = registerOptions(second);
        var key = new AttackKey();
        var pk = publicKey(optionsSecond);
        // The credential answers the second flow's challenge and user but is posted under the first flow id.
        var mixed = Map.of("flowId", flowId(optionsFirst), "credential",
                key.create(pk.path("challenge").asString(), "localhost", pk.path("user").path("id").asString()));

        assertInvalidCredentials(http.post("/api/auth/register/verify", mixed));

        assertThat(count("SELECT count(*) FROM users WHERE handle IN (?, ?)", first, second)).isZero();
    }

    @Test
    void expiredChallengesAreRejectedInEveryFlow() {
        var alice = register(newHandle());
        String fresh = newHandle();
        var register = registerOptions(fresh);
        var login = loginOptions(alice.handle());
        var recover = recoverOptions(alice.handle(), alice.codes().getFirst());
        for (var options : List.of(register, login, recover)) {
            jdbc.sql("UPDATE challenges SET expires_at = now() - interval '1 second' WHERE id = ?")
                    .param(UUID.fromString(flowId(options))).update();
        }

        assertInvalidCredentials(http.post("/api/auth/register/verify", attest(register, new AttackKey())));
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(login, alice.key())));
        assertInvalidCredentials(http.post("/api/auth/recover/verify", attest(recover, new AttackKey())));

        assertThat(count("SELECT count(*) FROM users WHERE handle = ?", fresh)).isZero();
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", alice.id())).isZero();
    }

    @Test
    void challengeLifetimeIsAtMostFiveMinutes() {
        var options = registerOptions(newHandle());

        assertThat(count("SELECT count(*) FROM challenges WHERE id = ? AND expires_at <= now() + interval '5 minutes'",
                        UUID.fromString(flowId(options))))
                .isEqualTo(1);
    }

    @Test
    void unknownOrBrokenFlowIdsAreRejectedWithoutLeaks() {
        var key = new AttackKey();
        var credential = key.get("AAAA", "localhost");

        var unknown = http.post("/api/auth/login/verify", Map.of("flowId", UUID.randomUUID().toString(), "credential", credential));
        var notUuid = http.post("/api/auth/login/verify", Map.of("flowId", "not-a-uuid", "credential", credential));
        var missing = http.post("/api/auth/login/verify", Map.of("credential", credential));

        assertInvalidCredentials(unknown);
        assertThat(notUuid.status()).isEqualTo(400);
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.errorCode()).isEqualTo("invalid_input");
    }

    @Test
    void failedVerifyBurnsTheChallengeButOnlyTheSameFlow() {
        var alice = register(newHandle());
        var options = loginOptions(alice.handle());
        alice.key().origin = "https://evil.example";
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(options, alice.key())));
        alice.key().origin = Http.ORIGIN;

        // The burnt flow stays dead, a fresh one works.
        assertInvalidCredentials(http.post("/api/auth/login/verify", sign(options, alice.key())));
        assertThat(login(alice.handle(), alice.key()).status()).isEqualTo(200);
    }
}
