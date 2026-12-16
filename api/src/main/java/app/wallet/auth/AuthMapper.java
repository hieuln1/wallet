// nexxo-fp: c9be676c
package app.wallet.auth;

import app.wallet.common.CurrentUser;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface AuthMapper {
    void insertUser(UUID id, String handle);

    UUID findUserId(String handle);

    String findHandle(UUID userId);

    void insertChallenge(UUID id, String purpose, String handle, String requestJson, long lifetimeSeconds);

    /** Marks a live, unused challenge as used and returns it; null if there is none. */
    Challenge useChallenge(UUID id, String purpose);

    void insertPasskey(byte[] credentialId, UUID userId, byte[] publicKey, long signatureCount);

    List<byte[]> findCredentialIds(String handle);

    List<Passkey> findPasskeys(byte[] credentialId);

    int updateSignatureCount(byte[] credentialId, UUID userId, long signatureCount);

    void deletePasskeys(UUID userId);

    void insertRecoveryCode(UUID userId, String codeHash);

    int countUnusedRecoveryCodes(UUID userId, String codeHash);

    /** Returns 1 only for the one caller that used the code up. */
    int useRecoveryCode(UUID userId, String codeHash);

    void insertSession(String tokenHash, UUID userId, long lifetimeSeconds);

    CurrentUser findSessionUser(String tokenHash);

    UUID deleteSession(String tokenHash);

    void deleteSessions(UUID userId);

    record Challenge(String handle, String requestJson) {}

    record Passkey(byte[] credentialId, UUID userId, byte[] publicKey, long signatureCount) {}
}
