// nexxo-fp: c194bf5c
package app.wallet.attack.auth;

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
 * A software passkey for attacks: like the one in app.wallet.auth's tests, but every field a real
 * authenticator or browser fixes is a knob here (origin, RP id, flags, counter, ceremony type, credential id).
 */
final class AttackKey {
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final KeyPair keys;
    byte[] credentialId = new byte[32];
    byte[] userHandle;
    int counter;

    String origin = Http.ORIGIN;
    /** When set, used instead of the RP id the server asked for. */
    String rpIdOverride;
    boolean userVerified = true;
    boolean userPresent = true;
    /** When set, replaces "webauthn.create" / "webauthn.get" in the client data. */
    String typeOverride;
    /** When set, replaces the userHandle sent with an assertion. */
    byte[] userHandleOverride;
    boolean badPackedAttestation;

    AttackKey() {
        try {
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            keys = generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        new SecureRandom().nextBytes(credentialId);
    }

    private AttackKey(AttackKey other) {
        keys = other.keys;
        credentialId = other.credentialId.clone();
        userHandle = other.userHandle == null ? null : other.userHandle.clone();
        counter = other.counter;
    }

    /** The same device, copied (a cloned authenticator). */
    AttackKey duplicate() {
        return new AttackKey(this);
    }

    String id() {
        return B64.encodeToString(credentialId);
    }

    static byte[] decode(String base64url) {
        return Base64.getUrlDecoder().decode(base64url);
    }

    static String encode(byte[] bytes) {
        return B64.encodeToString(bytes);
    }

    /** Answer to register/recover options. */
    Map<String, Object> create(String challenge, String rpId, String userId) {
        userHandle = decode(userId);
        String rp = rpIdOverride != null ? rpIdOverride : rpId;
        byte[] authData = concat(
                authData(rp, 0x40),
                new byte[16],
                ByteBuffer.allocate(2).putShort((short) credentialId.length).array(),
                credentialId,
                coseKey());
        var attestation = new LinkedHashMap<Object, Object>();
        if (badPackedAttestation) {
            attestation.put("fmt", "packed");
            attestation.put("attStmt", Map.of("alg", -7, "sig", new byte[70]));
        } else {
            attestation.put("fmt", "none");
            attestation.put("attStmt", Map.of());
        }
        attestation.put("authData", authData);
        return credential(Map.of(
                "clientDataJSON", B64.encodeToString(clientData(typeOverride != null ? typeOverride : "webauthn.create", challenge)),
                "attestationObject", B64.encodeToString(cbor(attestation)),
                "authenticatorData", B64.encodeToString(authData),
                "publicKey", B64.encodeToString(keys.getPublic().getEncoded()),
                "publicKeyAlgorithm", -7,
                "transports", List.of("internal")));
    }

    /** Answer to login options. The counter goes up by one first, as a real authenticator's does. */
    Map<String, Object> get(String challenge, String rpId) {
        counter++;
        String rp = rpIdOverride != null ? rpIdOverride : rpId;
        byte[] authData = authData(rp, 0);
        byte[] clientData = clientData(typeOverride != null ? typeOverride : "webauthn.get", challenge);
        try {
            var signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(keys.getPrivate());
            signature.update(concat(authData, sha256(clientData)));
            var response = new LinkedHashMap<String, Object>();
            response.put("clientDataJSON", B64.encodeToString(clientData));
            response.put("authenticatorData", B64.encodeToString(authData));
            response.put("signature", B64.encodeToString(signature.sign()));
            byte[] handle = userHandleOverride != null ? userHandleOverride : userHandle;
            if (handle != null) {
                response.put("userHandle", B64.encodeToString(handle));
            }
            return credential(response);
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
        int flags = (userPresent ? 0x01 : 0) | (userVerified ? 0x04 : 0) | extraFlags;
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
        key.put(1, 2);
        key.put(3, -7);
        key.put(-1, 1);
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
