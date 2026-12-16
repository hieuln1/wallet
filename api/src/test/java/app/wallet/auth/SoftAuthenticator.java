// nexxo-fp: 3a8a2d1d
package app.wallet.auth;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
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
import java.util.List;
import java.util.Map;

/**
 * A passkey in software: ES256, "none" attestation, answers in the shape of the browser's credential.toJSON().
 * It takes the publicKey options the server returned.
 */
class SoftAuthenticator {
    private static final int USER_PRESENT = 0x01;
    private static final int USER_VERIFIED = 0x04;
    private static final int ATTESTED_DATA = 0x40;
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair keys;
    private final byte[] credentialId = new byte[32];
    private byte[] userHandle;
    private int counter;

    String origin = "http://localhost:8080";
    boolean verifiesUser = true;

    SoftAuthenticator() {
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            keys = generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        new SecureRandom().nextBytes(credentialId);
    }

    String id() {
        return B64.encodeToString(credentialId);
    }

    Map<String, Object> create(String challenge, String rpId, String userId) {
        userHandle = Base64.getUrlDecoder().decode(userId);
        byte[] authData = concat(
                authData(rpId, ATTESTED_DATA),
                new byte[16],
                ByteBuffer.allocate(2).putShort((short) credentialId.length).array(),
                credentialId,
                coseKey());
        var attestation = new LinkedHashMap<Object, Object>();
        attestation.put("fmt", "none");
        attestation.put("attStmt", Map.of());
        attestation.put("authData", authData);
        return credential(Map.of(
                "clientDataJSON", B64.encodeToString(clientData("webauthn.create", challenge)),
                "attestationObject", B64.encodeToString(cbor(attestation)),
                "authenticatorData", B64.encodeToString(authData),
                "publicKey", B64.encodeToString(keys.getPublic().getEncoded()),
                "publicKeyAlgorithm", -7,
                "transports", List.of("internal")));
    }

    Map<String, Object> get(String challenge, String rpId) {
        counter++;
        byte[] authData = authData(rpId, 0);
        byte[] clientData = clientData("webauthn.get", challenge);
        try {
            var signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(keys.getPrivate());
            signature.update(concat(authData, sha256(clientData)));
            return credential(Map.of(
                    "clientDataJSON", B64.encodeToString(clientData),
                    "authenticatorData", B64.encodeToString(authData),
                    "signature", B64.encodeToString(signature.sign()),
                    "userHandle", B64.encodeToString(userHandle)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> credential(Map<String, Object> response) {
        return Map.of(
                "id", id(),
                "rawId", id(),
                "type", "public-key",
                "authenticatorAttachment", "platform",
                "clientExtensionResults", Map.of(),
                "response", response);
    }

    private byte[] authData(String rpId, int extraFlags) {
        int flags = USER_PRESENT | (verifiesUser ? USER_VERIFIED : 0) | extraFlags;
        return concat(
                sha256(rpId.getBytes(StandardCharsets.UTF_8)),
                new byte[] {(byte) flags},
                ByteBuffer.allocate(4).putInt(counter).array());
    }

    private byte[] clientData(String type, String challenge) {
        return ("{\"type\":\"" + type + "\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + origin
                        + "\",\"crossOrigin\":false}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private byte[] coseKey() {
        var point = ((ECPublicKey) keys.getPublic()).getW();
        var key = new LinkedHashMap<Object, Object>();
        key.put(1, 2); // key type EC2
        key.put(3, -7); // ES256
        key.put(-1, 1); // curve P-256
        key.put(-2, unsigned32(point.getAffineX()));
        key.put(-3, unsigned32(point.getAffineY()));
        return cbor(key);
    }

    private static byte[] unsigned32(BigInteger value) {
        byte[] bytes = value.toByteArray();
        byte[] out = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, out, 32 - length, length);
        return out;
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] concat(byte[]... parts) {
        var out = new ByteArrayOutputStream();
        Arrays.stream(parts).forEach(out::writeBytes);
        return out.toByteArray();
    }

    /** Just enough CBOR: small integers, byte strings, text strings and maps. */
    private static byte[] cbor(Object value) {
        return switch (value) {
            case Integer n -> n >= 0 ? head(0, n) : head(1, -1 - n);
            case byte[] bytes -> concat(head(2, bytes.length), bytes);
            case String text -> {
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                yield concat(head(3, bytes.length), bytes);
            }
            case Map<?, ?> map -> {
                var out = new ByteArrayOutputStream();
                out.writeBytes(head(5, map.size()));
                map.forEach((k, v) -> {
                    out.writeBytes(cbor(k));
                    out.writeBytes(cbor(v));
                });
                yield out.toByteArray();
            }
            default -> throw new IllegalArgumentException(value.getClass().getName());
        };
    }

    private static byte[] head(int major, int n) {
        if (n < 24) {
            return new byte[] {(byte) (major << 5 | n)};
        }
        if (n < 256) {
            return new byte[] {(byte) (major << 5 | 24), (byte) n};
        }
        return new byte[] {(byte) (major << 5 | 25), (byte) (n >> 8), (byte) n};
    }
}
