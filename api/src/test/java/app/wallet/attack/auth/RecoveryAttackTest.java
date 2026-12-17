// nexxo-fp: 208b6ce6
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Attacks on one-time recovery codes. All of these are expected to hold. */
@WalletTest
class RecoveryAttackTest extends AttackBase {
    @Test
    void oneCodeUsedByEightParallelRecoveriesWinsOnce() {
        var alice = register(newHandle());
        String code = alice.codes().getFirst();
        var keys = new ArrayList<AttackKey>();
        var verifies = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 8; i++) {
            var key = new AttackKey();
            keys.add(key);
            verifies.add(attest(recoverOptions(alice.handle(), code), key));
        }

        List<Callable<Http.Reply>> tasks = verifies.stream()
                .<Callable<Http.Reply>>map(v -> () -> http.post("/api/auth/recover/verify", v))
                .toList();
        var replies = together(tasks);

        assertThat(replies.stream().filter(r -> r.status() == 200)).hasSize(1);
        assertThat(replies.stream().filter(r -> r.status() != 200)).allSatisfy(r -> assertInvalidCredentials(r));
        assertThat(count("SELECT count(*) FROM passkeys WHERE user_id = ?", alice.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", alice.id())).isEqualTo(1);
        int winner = 0;
        for (int i = 0; i < 8; i++) {
            if (replies.get(i).status() == 200) {
                winner = i;
            }
        }
        assertThat(login(alice.handle(), keys.get(winner)).status()).isEqualTo(200);
    }

    @Test
    void aCodeOfOneUserDoesNothingForAnother() {
        var alice = register(newHandle());
        var bob = register(newHandle());
        String alicesCode = alice.codes().getFirst();

        assertInvalidCredentials(recoverOptions(bob.handle(), alicesCode));
        assertInvalidCredentials(recoverOptions(bob.handle(), alicesCode.toUpperCase(Locale.ROOT)));

        assertThat(count("SELECT count(*) FROM recovery_codes WHERE used_at IS NOT NULL AND user_id IN (?, ?)", alice.id(), bob.id())).isZero();
        assertThat(login(bob.handle(), bob.key()).status()).isEqualTo(200);
        assertThat(recoverOptions(alice.handle(), alicesCode).status()).isEqualTo(200);
    }

    @Test
    void notACodeIsNeverAccepted() {
        var alice = register(newHandle());
        String code = alice.codes().getFirst();
        String hash = jdbc.sql("SELECT code_hash FROM recovery_codes WHERE user_id = ? AND code_hash = ?")
                .params(alice.id(), sha256(code.replace("-", ""))).query(String.class).single();
        var attempts = new ArrayList<String>(List.of(
                "", " ", "-", "----", "0", code.substring(0, 8), code + "0", code.substring(1),
                hash, // the stored hash is not the secret
                sha256(code), "%", "' OR '1'='1", "a".repeat(5000)));

        for (String attempt : attempts) {
            var reply = recoverOptions(alice.handle(), attempt);
            assertThat(reply.status()).as("code '%s'", attempt.length() > 40 ? "long" : attempt).isIn(400, 401);
            assertThat(reply.text()).doesNotContain("challenge");
        }
        var noCode = http.post("/api/auth/recover/options", Map.of("handle", alice.handle()));
        assertThat(noCode.status()).isEqualTo(400);
        var nullCode = new HashMap<String, Object>();
        nullCode.put("handle", alice.handle());
        nullCode.put("code", null);
        assertThat(http.post("/api/auth/recover/options", nullCode).status()).isEqualTo(400);
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", alice.id())).isZero();
    }

    @Test
    void recoveryEndsEveryOldSessionAndOutstandingLoginChallenge() {
        var alice = register(newHandle());
        var second = login(alice.handle(), alice.key());
        var third = login(alice.handle(), alice.key());
        var staleLogin = sign(loginOptions(alice.handle()), alice.key()); // a thief's pending sign-in with the old key
        assertThat(signedIn(alice.cookie())).isTrue();

        var newKey = new AttackKey();
        var recovered = recover(alice.handle(), alice.codes().get(2), newKey);

        assertThat(recovered.status()).isEqualTo(200);
        for (String cookie : List.of(alice.cookie(), second.cookie(), third.cookie())) {
            assertThat(signedIn(cookie)).isFalse();
        }
        assertThat(signedIn(recovered.cookie())).isTrue();
        assertInvalidCredentials(http.post("/api/auth/login/verify", staleLogin));
        assertInvalidCredentials(login(alice.handle(), alice.key()));
        assertThat(login(alice.handle(), newKey).status()).isEqualTo(200);
    }

    @Test
    void aSpentCodeStaysSpentInEveryWritingOfIt() {
        var alice = register(newHandle());
        String code = alice.codes().getFirst();
        assertThat(recover(alice.handle(), code, new AttackKey()).status()).isEqualTo(200);

        for (String variant : List.of(code, code.toUpperCase(Locale.ROOT), code.replace("-", ""), " " + code + " ",
                code.replace("-", " "), code.replace("-", "\n"))) {
            assertInvalidCredentials(recoverOptions(alice.handle(), variant));
        }
    }

    @Test
    void aFailedPasskeyAnswerDoesNotSpendTheCode() {
        var alice = register(newHandle());
        String code = alice.codes().getFirst();
        var bad = new AttackKey();
        bad.userVerified = false;
        var options = recoverOptions(alice.handle(), code);

        assertInvalidCredentials(http.post("/api/auth/recover/verify", attest(options, bad)));

        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", alice.id())).isZero();
        assertThat(login(alice.handle(), alice.key()).status()).isEqualTo(200); // the old passkey was not removed either
        assertThat(recover(alice.handle(), code, new AttackKey()).status()).isEqualTo(200);
    }

    @Test
    void recoverOptionsDoNotTellUnknownHandleFromWrongCode() {
        var alice = register(newHandle());

        var unknownHandle = recoverOptions(newHandle(), alice.codes().getFirst());
        var wrongCode = recoverOptions(alice.handle(), "00000000-00000000-00000000-00000000");

        assertThat(unknownHandle.status()).isEqualTo(wrongCode.status());
        assertThat(unknownHandle.text()).isEqualTo(wrongCode.text());
    }

    @Test
    void recoveryCodesAreNotStoredOrEchoedInPlaintext() {
        var alice = register(newHandle());
        String code = alice.codes().getFirst();
        var options = recoverOptions(alice.handle(), code);
        assertThat(options.text()).doesNotContain(code).doesNotContain(code.replace("-", ""))
                .doesNotContain(sha256(code.replace("-", "")));

        var stored = jdbc.sql("SELECT request_json FROM challenges WHERE handle = ?").param(alice.handle())
                .query(String.class).list();
        assertThat(String.join("\n", stored)).doesNotContain(code).doesNotContain(code.replace("-", ""));
        assertThat(jdbc.sql("SELECT code_hash FROM recovery_codes WHERE user_id = ?").param(alice.id())
                        .query(String.class).list())
                .doesNotContain(code, code.replace("-", ""));
        assertThat(jdbc.sql("SELECT detail::text FROM audit_events WHERE user_id = ?").param(alice.id())
                        .query(String.class).list().toString())
                .doesNotContain(code.replace("-", ""));
    }
}
