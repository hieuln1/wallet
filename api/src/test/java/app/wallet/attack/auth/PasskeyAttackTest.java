// nexxo-fp: 740c29f4
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Attacks on the WebAuthn checks. All of these are expected to hold. */
@WalletTest
class PasskeyAttackTest extends AttackBase {
    private static final List<String> WRONG_ORIGINS = List.of(
            "https://evil.example", "http://localhost:8080/", "HTTP://LOCALHOST:8080", "http://LOCALHOST:8080",
            "https://localhost:8080", "http://localhost", "http://localhost:80", "http://localhost:8081",
            "http://localhost:8080.evil.example", "http://127.0.0.1:8080", "null", "");
    private static final List<String> WRONG_RP_IDS =
            List.of("evil.example", "localhost.evil.example", "LOCALHOST", "localhost.", "sub.localhost", "127.0.0.1", "");

    @Test
    void anotherUsersCredentialNeverSignsInAsTheVictim() {
        var alice = register(newHandle());
        var mallory = register(newHandle());

        assertInvalidCredentials(login(alice.handle(), mallory.key()));
        // Claiming Alice's user handle (which Mallory could learn) does not help either.
        mallory.key().userHandleOverride = alice.key().userHandle;
        assertInvalidCredentials(login(alice.handle(), mallory.key()));
        // Nor does naming Mallory's own handle while presenting Alice's key.
        mallory.key().userHandleOverride = null;
        assertInvalidCredentials(login(mallory.handle(), alice.key()));
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", alice.id())).isEqualTo(1);
    }

    @Test
    void knowingTheVictimsCredentialIdWithAnotherKeyPairDoesNotHelp() {
        var alice = register(newHandle());
        String leakedId = loginOptions(alice.handle()).body().path("publicKey").path("allowCredentials").path(0).path("id").asString();
        var forger = new AttackKey();
        forger.credentialId = AttackKey.decode(leakedId);
        forger.userHandle = alice.key().userHandle;

        assertInvalidCredentials(login(alice.handle(), forger));
    }

    @Test
    void aSignatureCounterThatDoesNotGrowIsRejected() {
        var alice = register(newHandle());
        var clone = alice.key().duplicate();
        for (int i = 0; i < 4; i++) {
            assertThat(login(alice.handle(), alice.key()).status()).isEqualTo(200);
        }
        assertThat(count("SELECT signature_count FROM passkeys WHERE user_id = ?", alice.id())).isEqualTo(4);

        clone.counter = 1; // the clone's next assertion carries counter 2
        assertInvalidCredentials(login(alice.handle(), clone));
        clone.counter = 3; // counter 4: equal to the stored one
        assertInvalidCredentials(login(alice.handle(), clone));

        assertThat(count("SELECT signature_count FROM passkeys WHERE user_id = ?", alice.id())).isEqualTo(4);
        assertThat(login(alice.handle(), alice.key()).status()).isEqualTo(200); // counter 5
    }

    @Test
    void userVerificationAndPresenceAreRequiredEverywhere() {
        var alice = register(newHandle());
        for (Consumer<AttackKey> weaken : List.<Consumer<AttackKey>>of(k -> k.userVerified = false, k -> k.userPresent = false)) {
            var weak = new AttackKey();
            weaken.accept(weak);
            assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), weak)));
            assertInvalidCredentials(http.post("/api/auth/recover/verify",
                    attest(recoverOptions(alice.handle(), alice.codes().getFirst()), weak)));
            var weakLogin = alice.key().duplicate();
            weaken.accept(weakLogin);
            assertInvalidCredentials(login(alice.handle(), weakLogin));
        }
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", alice.id())).isZero();
    }

    @Test
    void wrongOriginInClientDataIsRejectedEverywhere() {
        var alice = register(newHandle());
        for (String origin : WRONG_ORIGINS) {
            var key = new AttackKey();
            key.origin = origin;
            assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), key)));
            var recoverKey = new AttackKey();
            recoverKey.origin = origin;
            assertInvalidCredentials(http.post("/api/auth/recover/verify",
                    attest(recoverOptions(alice.handle(), alice.codes().getFirst()), recoverKey)));
            var login = alice.key().duplicate();
            login.origin = origin;
            assertInvalidCredentials(login(alice.handle(), login));
        }
    }

    @Test
    void wrongRpIdHashIsRejectedEverywhere() {
        var alice = register(newHandle());
        for (String rpId : WRONG_RP_IDS) {
            var key = new AttackKey();
            key.rpIdOverride = rpId;
            assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), key)));
            var recoverKey = new AttackKey();
            recoverKey.rpIdOverride = rpId;
            assertInvalidCredentials(http.post("/api/auth/recover/verify",
                    attest(recoverOptions(alice.handle(), alice.codes().getFirst()), recoverKey)));
            var login = alice.key().duplicate();
            login.rpIdOverride = rpId;
            assertInvalidCredentials(login(alice.handle(), login));
        }
    }

    @Test
    void ceremonyTypeInClientDataMustMatch() {
        var alice = register(newHandle());
        var swapped = new AttackKey();
        swapped.typeOverride = "webauthn.get";
        assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), swapped)));
        var login = alice.key().duplicate();
        login.typeOverride = "webauthn.create";
        assertInvalidCredentials(login(alice.handle(), login));
    }

    @Test
    void aCredentialIdThatAlreadyExistsCannotBeRegisteredAgain() {
        var victim = register(newHandle());
        byte[] storedKey = jdbc.sql("SELECT public_key FROM passkeys WHERE user_id = ?").param(victim.id())
                .query(byte[].class).single();
        var attacker = new AttackKey();
        attacker.credentialId = victim.key().credentialId.clone();

        assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), attacker)));

        var mallory = register(newHandle());
        var viaRecovery = new AttackKey();
        viaRecovery.credentialId = victim.key().credentialId.clone();
        assertInvalidCredentials(http.post("/api/auth/recover/verify",
                attest(recoverOptions(mallory.handle(), mallory.codes().getFirst()), viaRecovery)));

        assertThat(jdbc.sql("SELECT public_key FROM passkeys WHERE credential_id = ?").param(victim.key().credentialId)
                        .query(byte[].class).single())
                .isEqualTo(storedKey);
        assertThat(login(victim.handle(), victim.key()).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ? AND used_at IS NOT NULL", mallory.id())).isZero();
    }

    @Test
    void aBrokenPackedAttestationIsRejected() {
        var key = new AttackKey();
        key.badPackedAttestation = true;
        String handle = newHandle();

        assertInvalidCredentials(http.post("/api/auth/register/verify", attest(registerOptions(handle), key)));

        assertThat(count("SELECT count(*) FROM users WHERE handle = ?", handle)).isZero();
    }

    @Test
    void aWrongUserHandleInTheAssertionIsRejected() {
        var alice = register(newHandle());
        var key = alice.key().duplicate();
        key.userHandleOverride = new byte[16];

        assertInvalidCredentials(login(alice.handle(), key));
        key.userHandleOverride = new byte[3];
        assertInvalidCredentials(login(alice.handle(), key));
    }
}
