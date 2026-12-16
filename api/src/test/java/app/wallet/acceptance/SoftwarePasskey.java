// nexxo-fp: 8720530c
package app.wallet.acceptance;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * An ES256 passkey in software, answering WebAuthn options with the JSON that credential.toJSON() produces. It always
 * reports signature counter 0, as synced passkeys do, so a replayed login is only stopped by single-use challenges.
 */
final class SoftwarePasskey {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final int USER_PRESENT = 0x01;
    private static final int USER_VERIFIED = 0x04;
    private static final int HAS_CREDENTIAL = 0x40;

    private final KeyPair keys;
    private final byte[] credentialId;
    private String userHandle;
    boolean verifiesUser = true;

    SoftwarePasskey() {
        this(randomId());
    }

    /** A second passkey claiming the same credential id but holding another private key. */
    SoftwarePasskey impostor() {
        var impostor = new SoftwarePasskey(credentialId);
        impostor.userHandle = userHandle;
        return impostor;
    }

    private SoftwarePasskey(byte[] credentialId) {
        this.credentialId = credentialId;
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            keys = generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The answer to navigator.credentials.create. */
    Map<String, Object> create(JsonNode options, String origin) {
        userHandle = options.path("user").path("id").asString();
        var point = ((ECPublicKey) keys.getPublic()).getW();
        var authData = new ByteArrayOutputStream();
        authData.writeBytes(authData(options.path("rp").path("id").asString(), HAS_CREDENTIAL));
        authData.writeBytes(new byte[16]); // AAGUID
        authData.writeBytes(ByteBuffer.allocate(2).putShort((short) credentialId.length).array());
        authData.writeBytes(credentialId);
        // COSE key, CBOR: {1: 2 (EC2), 3: -7 (ES256), -1: 1 (P-256), -2: x, -3: y}
        authData.writeBytes(new byte[] {(byte) 0xa5, 0x01, 0x02, 0x03, 0x26, 0x20, 0x01, 0x21, 0x58, 0x20});
        authData.writeBytes(fixed32(point.getAffineX()));
        authData.writeBytes(new byte[] {0x22, 0x58, 0x20});
        authData.writeBytes(fixed32(point.getAffineY()));

        // CBOR: {"fmt": "none", "attStmt": {}, "authData": bytes}
        var attestation = new ByteArrayOutputStream();
        attestation.write(0xa3);
        cborText(attestation, "fmt");
        cborText(attestation, "none");
        cborText(attestation, "attStmt");
        attestation.write(0xa0);
        cborText(attestation, "authData");
        attestation.write(0x59);
        attestation.writeBytes(ByteBuffer.allocate(2).putShort((short) authData.size()).array());
        attestation.writeBytes(authData.toByteArray());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", B64.encodeToString(clientData("webauthn.create", options, origin)));
        response.put("attestationObject", B64.encodeToString(attestation.toByteArray()));
        response.put("transports", new String[] {"internal"});
        return credential(response);
    }

    /** The answer to navigator.credentials.get. */
    Map<String, Object> get(JsonNode options, String origin) {
        byte[] authData = authData(options.path("rpId").asString(), 0);
        byte[] clientData = clientData("webauthn.get", options, origin);
        byte[] signature;
        try {
            var signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(keys.getPrivate());
            signer.update(authData);
            signer.update(sha256(clientData));
            signature = signer.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("clientDataJSON", B64.encodeToString(clientData));
        response.put("authenticatorData", B64.encodeToString(authData));
        response.put("signature", B64.encodeToString(signature));
        response.put("userHandle", userHandle);
        return credential(response);
    }

    private Map<String, Object> credential(Map<String, Object> response) {
        Map<String, Object> credential = new LinkedHashMap<>();
        credential.put("id", B64.encodeToString(credentialId));
        credential.put("rawId", B64.encodeToString(credentialId));
        credential.put("type", "public-key");
        credential.put("response", response);
        credential.put("clientExtensionResults", Map.of());
        return credential;
    }

    private byte[] authData(String rpId, int extraFlags) {
        int flags = USER_PRESENT | (verifiesUser ? USER_VERIFIED : 0) | extraFlags;
        return ByteBuffer.allocate(37)
                .put(sha256(rpId.getBytes(StandardCharsets.UTF_8)))
                .put((byte) flags)
                .putInt(0)
                .array();
    }

    private static byte[] clientData(String type, JsonNode options, String origin) {
        String json = "{\"type\":\"" + type + "\",\"challenge\":\"" + options.path("challenge").asString()
                + "\",\"origin\":\"" + origin + "\",\"crossOrigin\":false}";
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static void cborText(ByteArrayOutputStream out, String text) {
        out.write(0x60 + text.length()); // only for strings shorter than 24 bytes
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] fixed32(java.math.BigInteger value) {
        byte[] bytes = value.toByteArray();
        byte[] out = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, out, 32 - length, length);
        return out;
    }

    private static byte[] randomId() {
        byte[] id = new byte[32];
        new SecureRandom().nextBytes(id);
        return Arrays.copyOf(id, id.length);
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
