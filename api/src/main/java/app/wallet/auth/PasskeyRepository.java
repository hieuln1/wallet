// nexxo-fp: de628a5d
package app.wallet.auth;

import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Gives the WebAuthn library its view of users and passkeys. The WebAuthn user handle is the user id. */
@Component
class PasskeyRepository implements CredentialRepository {
    private final AuthMapper mapper;

    PasskeyRepository(AuthMapper mapper) {
        this.mapper = mapper;
    }

    static ByteArray userHandle(UUID userId) {
        return new ByteArray(ByteBuffer.allocate(16)
                .putLong(userId.getMostSignificantBits())
                .putLong(userId.getLeastSignificantBits())
                .array());
    }

    static UUID userId(ByteArray userHandle) {
        var buffer = ByteBuffer.wrap(userHandle.getBytes());
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    @Override
    public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String handle) {
        return mapper.findCredentialIds(handle).stream()
                .map(id -> PublicKeyCredentialDescriptor.builder().id(new ByteArray(id)).build())
                .collect(Collectors.toSet());
    }

    @Override
    public Optional<ByteArray> getUserHandleForUsername(String handle) {
        return Optional.ofNullable(mapper.findUserId(handle)).map(PasskeyRepository::userHandle);
    }

    @Override
    public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
        if (userHandle.size() != 16) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.findHandle(userId(userHandle)));
    }

    @Override
    public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
        return lookupAll(credentialId).stream()
                .filter(c -> c.getUserHandle().equals(userHandle))
                .findFirst();
    }

    @Override
    public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
        return mapper.findPasskeys(credentialId.getBytes()).stream()
                .map(p -> RegisteredCredential.builder()
                        .credentialId(new ByteArray(p.credentialId()))
                        .userHandle(userHandle(p.userId()))
                        .publicKeyCose(new ByteArray(p.publicKey()))
                        .signatureCount(p.signatureCount())
                        .build())
                .collect(Collectors.toSet());
    }
}
