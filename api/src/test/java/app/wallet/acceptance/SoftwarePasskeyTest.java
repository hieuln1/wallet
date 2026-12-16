// nexxo-fp: 63e47b6b
package app.wallet.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import com.yubico.webauthn.data.RelyingPartyIdentity;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks the test fixture, not the application: the Yubico library accepts SoftwarePasskey. If this fails, the failures
 * in AuthAcceptanceTest say nothing about the application.
 */
class SoftwarePasskeyTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ByteArray USER_HANDLE = new ByteArray(new byte[] {1, 2, 3, 4});
    private final List<RegisteredCredential> stored = new ArrayList<>();

    private final CredentialRepository repository = new CredentialRepository() {
        @Override
        public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String username) {
            return stored.stream()
                    .map(c -> PublicKeyCredentialDescriptor.builder().id(c.getCredentialId()).build())
                    .collect(Collectors.toSet());
        }

        @Override
        public Optional<ByteArray> getUserHandleForUsername(String username) {
            return Optional.of(USER_HANDLE);
        }

        @Override
        public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
            return Optional.of("alice");
        }

        @Override
        public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
            return stored.stream().filter(c -> c.getCredentialId().equals(credentialId)).findFirst();
        }

        @Override
        public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
            return stored.stream().filter(c -> c.getCredentialId().equals(credentialId)).collect(Collectors.toSet());
        }
    };

    private final RelyingParty relyingParty = RelyingParty.builder()
            .identity(RelyingPartyIdentity.builder().id("localhost").name("Wallet").build())
            .credentialRepository(repository)
            .origins(Set.of(Api.ORIGIN))
            .build();

    @Test
    void yubicoAcceptsRegistrationAndAssertion() throws Exception {
        var passkey = new SoftwarePasskey();
        register(passkey);

        assertThat(login(passkey)).isTrue();
        assertThatThrownBy(() -> login(passkey.impostor())).isInstanceOf(Exception.class);
        passkey.verifiesUser = false;
        assertThatThrownBy(() -> login(passkey)).isInstanceOf(Exception.class);
    }

    // By reflection: these methods throw a Jackson 2 exception, and Jackson 2 is not on the compile classpath.
    private static JsonNode json(Object request, String method) throws Exception {
        return JSON.readTree((String) request.getClass().getMethod(method).invoke(request));
    }

    private void register(SoftwarePasskey passkey) throws Exception {
        var request = relyingParty.startRegistration(StartRegistrationOptions.builder()
                .user(UserIdentity.builder().name("alice").displayName("alice").id(USER_HANDLE).build())
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                        .userVerification(UserVerificationRequirement.REQUIRED)
                        .build())
                .build());
        JsonNode options = json(request, "toCredentialsCreateJson").path("publicKey");
        var result = relyingParty.finishRegistration(FinishRegistrationOptions.builder()
                .request(request)
                .response(PublicKeyCredential.parseRegistrationResponseJson(
                        JSON.writeValueAsString(passkey.create(options, Api.ORIGIN))))
                .build());
        stored.add(RegisteredCredential.builder()
                .credentialId(result.getKeyId().getId())
                .userHandle(USER_HANDLE)
                .publicKeyCose(result.getPublicKeyCose())
                .signatureCount(result.getSignatureCount())
                .build());
    }

    private boolean login(SoftwarePasskey passkey) throws Exception {
        AssertionRequest request = relyingParty.startAssertion(StartAssertionOptions.builder()
                .username("alice")
                .userVerification(UserVerificationRequirement.REQUIRED)
                .build());
        JsonNode options = json(request, "toCredentialsGetJson").path("publicKey");
        return relyingParty.finishAssertion(FinishAssertionOptions.builder()
                        .request(request)
                        .response(PublicKeyCredential.parseAssertionResponseJson(
                                JSON.writeValueAsString(passkey.get(options, Api.ORIGIN))))
                        .build())
                .isSuccess();
    }
}
