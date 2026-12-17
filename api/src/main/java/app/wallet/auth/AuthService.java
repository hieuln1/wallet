// nexxo-fp: 4e42a230
package app.wallet.auth;

import app.wallet.common.ApiException;
import app.wallet.common.AuditLog;
import app.wallet.common.ErrorCode;
import app.wallet.common.WelcomeGrant;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sign up, sign in, recover and sign out.
 * A challenge is used up before the answer is checked, outside the transaction, so a failed attempt
 * cannot be retried with it. Everything a successful attempt changes commits together.
 */
@Service
class AuthService {
    static final Duration CHALLENGE_LIFETIME = Duration.ofMinutes(5);
    private static final int RECOVERY_CODES = 10;
    private static final Pattern HANDLE = Pattern.compile("[a-z0-9_]{3,20}");

    record Ceremony(UUID flowId, JsonNode publicKey) {}

    record Registered(String handle, List<String> recoveryCodes, String sessionToken) {}

    record SignedIn(String handle, String sessionToken) {}

    /** What recover/verify needs from recover/options. */
    private record Recovery(String options, String codeHash) {}

    private final AuthMapper mapper;
    private final WebAuthn webAuthn;
    private final Sessions sessions;
    private final WelcomeGrant welcome;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    AuthService(AuthMapper mapper, WebAuthn webAuthn, Sessions sessions, WelcomeGrant welcome, AuditLog audit,
            TransactionTemplate tx, JsonMapper json) {
        this.mapper = mapper;
        this.webAuthn = webAuthn;
        this.sessions = sessions;
        this.welcome = welcome;
        this.audit = audit;
        this.tx = tx;
        this.json = json;
    }

    Ceremony registerOptions(String rawHandle) {
        String handle = normalise(rawHandle);
        if (mapper.findUserId(handle) != null) {
            throw handleTaken();
        }
        var options = webAuthn.startRegistration(UUID.randomUUID(), handle);
        return ceremony("register", handle, toJson(options), browserOptions(options));
    }

    Registered register(UUID flowId, String credential) {
        var challenge = use(flowId, "register");
        var options = creationOptions(challenge.requestJson());
        var passkey = webAuthn.finishRegistration(options, credential);
        UUID userId = PasskeyRepository.userId(options.getUser().getId());
        List<String> codes = IntStream.range(0, RECOVERY_CODES).mapToObj(i -> newRecoveryCode()).toList();

        String token = tx.execute(status -> {
            try {
                mapper.insertUser(userId, challenge.handle());
            } catch (DuplicateKeyException e) {
                throw handleTaken();
            }
            insertPasskey(userId, passkey);
            codes.forEach(code -> mapper.insertRecoveryCode(userId, codeHash(code)));
            String session = sessions.create(userId);
            audit.record(userId, "register", Map.of());
            welcome.grantWelcome(userId);
            return session;
        });
        return new Registered(challenge.handle(), codes, token);
    }

    Ceremony loginOptions(String rawHandle) {
        String handle = normalise(rawHandle);
        // An unknown handle gets options with a made-up credential id, so the answer does not tell it from a real
        // one, and fails at verify.
        var request = webAuthn.startLogin(handle);
        try {
            return ceremony("login", handle, request.toJson(),
                    json.readTree(request.toCredentialsGetJson()).get("publicKey"));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    SignedIn login(UUID flowId, String credential) {
        var challenge = use(flowId, "login");
        AssertionRequest request;
        try {
            request = AssertionRequest.fromJson(challenge.requestJson());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        var result = webAuthn.finishLogin(request, credential);
        UUID userId = PasskeyRepository.userId(result.getCredential().getUserHandle());

        String token = tx.execute(status -> {
            // No row means a recovery removed this passkey while we were checking it.
            if (mapper.updateSignatureCount(
                    result.getCredential().getCredentialId().getBytes(), userId, result.getSignatureCount()) != 1) {
                throw WebAuthn.invalid();
            }
            String session = sessions.create(userId);
            audit.record(userId, "login", Map.of());
            return session;
        });
        return new SignedIn(challenge.handle(), token);
    }

    Ceremony recoverOptions(String rawHandle, String code) {
        String handle = normalise(rawHandle);
        String codeHash = codeHash(code);
        UUID userId = mapper.findUserId(handle);
        if (userId == null || mapper.countUnusedRecoveryCodes(userId, codeHash) != 1) {
            throw WebAuthn.invalid();
        }
        var options = webAuthn.startRegistration(userId, handle);
        var stored = json.writeValueAsString(new Recovery(toJson(options), codeHash));
        return ceremony("recover", handle, stored, browserOptions(options));
    }

    /** The code is used up only here, so a cancelled passkey prompt does not waste it. */
    SignedIn recover(UUID flowId, String credential) {
        var challenge = use(flowId, "recover");
        var recovery = json.readValue(challenge.requestJson(), Recovery.class);
        var options = creationOptions(recovery.options());
        var passkey = webAuthn.finishRegistration(options, credential);
        UUID userId = PasskeyRepository.userId(options.getUser().getId());

        String token = tx.execute(status -> {
            if (mapper.useRecoveryCode(userId, recovery.codeHash()) != 1) {
                throw WebAuthn.invalid();
            }
            // Passkeys first: this waits for a sign-in in progress, whose session the next line then removes.
            mapper.deletePasskeys(userId);
            mapper.deleteSessions(userId);
            insertPasskey(userId, passkey);
            String session = sessions.create(userId);
            audit.record(userId, "recover", Map.of());
            return session;
        });
        return new SignedIn(challenge.handle(), token);
    }

    void logout(HttpServletRequest request) {
        tx.executeWithoutResult(status ->
                sessions.delete(request).ifPresent(userId -> audit.record(userId, "logout", Map.of())));
    }

    private static String normalise(String handle) {
        // Refuse non-ASCII before lower-casing: U+212A (Kelvin sign) would otherwise become a plain k.
        String stripped = handle == null ? "" : handle.strip();
        String normalised = stripped.chars().allMatch(c -> c < 128) ? stripped.toLowerCase(Locale.ROOT) : "";
        if (!HANDLE.matcher(normalised).matches()) {
            throw new ApiException(ErrorCode.INVALID_INPUT, "A handle is 3 to 20 letters, digits or underscores");
        }
        return normalised;
    }

    private static ApiException handleTaken() {
        return new ApiException(ErrorCode.HANDLE_TAKEN, "That handle is taken");
    }

    /** 128 random bits, shown as four groups of eight hex digits. */
    private static String newRecoveryCode() {
        return String.join("-", HexFormat.of().formatHex(Secrets.random(16)).split("(?<=\\G.{8})"));
    }

    /** Ignores case, spaces and hyphens, so a code typed by hand still matches. */
    private static String codeHash(String code) {
        if (code == null) {
            throw new ApiException(ErrorCode.INVALID_INPUT, "A recovery code is required");
        }
        return Secrets.sha256(code.toLowerCase(Locale.ROOT).replaceAll("[\\s-]", ""));
    }

    private Ceremony ceremony(String purpose, String handle, String requestJson, JsonNode publicKey) {
        UUID flowId = UUID.randomUUID();
        mapper.insertChallenge(flowId, purpose, handle, requestJson, CHALLENGE_LIFETIME.toSeconds());
        return new Ceremony(flowId, publicKey);
    }

    private AuthMapper.Challenge use(UUID flowId, String purpose) {
        var challenge = mapper.useChallenge(flowId, purpose);
        if (challenge == null) {
            throw WebAuthn.invalid();
        }
        return challenge;
    }

    private void insertPasskey(UUID userId, RegistrationResult passkey) {
        mapper.insertPasskey(
                passkey.getKeyId().getId().getBytes(),
                userId,
                passkey.getPublicKeyCose().getBytes(),
                passkey.getSignatureCount());
    }

    private JsonNode browserOptions(PublicKeyCredentialCreationOptions options) {
        try {
            return json.readTree(options.toCredentialsCreateJson()).get("publicKey");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toJson(PublicKeyCredentialCreationOptions options) {
        try {
            return options.toJson();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PublicKeyCredentialCreationOptions creationOptions(String stored) {
        try {
            return PublicKeyCredentialCreationOptions.fromJson(stored);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
