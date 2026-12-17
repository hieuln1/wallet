// nexxo-fp: e1d88573
package app.wallet.auth;

import app.wallet.common.ApiException;
import app.wallet.common.ErrorCode;
import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.AssertionResult;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import com.yubico.webauthn.data.RelyingPartyIdentity;
import com.yubico.webauthn.data.ResidentKeyRequirement;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import com.yubico.webauthn.exception.AssertionFailedException;
import com.yubico.webauthn.exception.RegistrationFailedException;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** The two WebAuthn ceremonies. User verification is required in both. */
@Component
class WebAuthn {
    private static final byte[] DECOY_KEY = Secrets.random(32);

    private final RelyingParty relyingParty;

    WebAuthn(
            PasskeyRepository passkeys,
            @Value("${wallet.rp-id}") String rpId,
            @Value("${wallet.origin}") String origin) {
        this.relyingParty = RelyingParty.builder()
                .identity(RelyingPartyIdentity.builder().id(rpId).name("Nexxo Wallet").build())
                .credentialRepository(passkeys)
                .origins(Set.of(origin))
                .build();
    }

    PublicKeyCredentialCreationOptions startRegistration(UUID userId, String handle) {
        var options = relyingParty.startRegistration(StartRegistrationOptions.builder()
                .user(UserIdentity.builder()
                        .name(handle)
                        .displayName(handle)
                        .id(PasskeyRepository.userHandle(userId))
                        .build())
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.PREFERRED)
                        .userVerification(UserVerificationRequirement.REQUIRED)
                        .build())
                .timeout(AuthService.CHALLENGE_LIFETIME.toMillis())
                .build());
        // Only recovery has old passkeys here, and it deletes them; excluding them would block the same device.
        return options.toBuilder().excludeCredentials(Set.of()).build();
    }

    AssertionRequest startLogin(String handle) {
        var request = relyingParty.startAssertion(StartAssertionOptions.builder()
                .username(handle)
                .userVerification(UserVerificationRequirement.REQUIRED)
                .timeout(AuthService.CHALLENGE_LIFETIME.toMillis())
                .build());
        if (!request.getPublicKeyCredentialRequestOptions().getAllowCredentials().orElse(List.of()).isEmpty()) {
            return request;
        }
        // No such user: offer one credential id that is stable for this handle and belongs to nobody.
        var decoy = PublicKeyCredentialDescriptor.builder()
                .id(new ByteArray(Secrets.hmac(DECOY_KEY, handle)))
                .build();
        return request.toBuilder()
                .publicKeyCredentialRequestOptions(request.getPublicKeyCredentialRequestOptions().toBuilder()
                        .allowCredentials(List.of(decoy))
                        .build())
                .build();
    }

    RegistrationResult finishRegistration(PublicKeyCredentialCreationOptions request, String credentialJson) {
        return verify(() -> relyingParty.finishRegistration(FinishRegistrationOptions.builder()
                .request(request)
                .response(PublicKeyCredential.parseRegistrationResponseJson(credentialJson))
                .build()));
    }

    AssertionResult finishLogin(AssertionRequest request, String credentialJson) {
        AssertionResult result = verify(() -> relyingParty.finishAssertion(FinishAssertionOptions.builder()
                .request(request)
                .response(PublicKeyCredential.parseAssertionResponseJson(credentialJson))
                .build()));
        if (!result.isSuccess()) {
            throw invalid();
        }
        return result;
    }

    static ApiException invalid() {
        return new ApiException(ErrorCode.INVALID_CREDENTIALS, "Could not verify your credentials");
    }

    private static <T> T verify(Callable<T> ceremony) {
        try {
            return ceremony.call();
        } catch (DataAccessException e) {
            throw e; // our database failing is not the caller's bad credential
        } catch (RegistrationFailedException | AssertionFailedException | IOException | RuntimeException e) {
            throw invalid();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
