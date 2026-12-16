// nexxo-fp: 456026cd
package app.wallet.auth;

import app.wallet.common.ApiException;
import app.wallet.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    record HandleRequest(String handle) {}

    record RecoverRequest(String handle, String code) {}

    record CeremonyResult(UUID flowId, JsonNode credential) {
        String json() {
            if (flowId == null || credential == null) {
                throw new ApiException(ErrorCode.INVALID_INPUT, "flowId and credential are required");
            }
            return credential.toString();
        }
    }

    record RegisteredBody(String handle, List<String> recoveryCodes) {}

    record HandleBody(String handle) {}

    private final AuthService auth;
    private final Sessions sessions;

    AuthController(AuthService auth, Sessions sessions) {
        this.auth = auth;
        this.sessions = sessions;
    }

    @PostMapping("/register/options")
    AuthService.Ceremony registerOptions(@RequestBody HandleRequest request) {
        return auth.registerOptions(request.handle());
    }

    @PostMapping("/register/verify")
    ResponseEntity<RegisteredBody> register(@RequestBody CeremonyResult result) {
        String credential = result.json();
        var registered = auth.register(result.flowId(), credential);
        return withCookie(sessions.cookie(registered.sessionToken()),
                new RegisteredBody(registered.handle(), registered.recoveryCodes()));
    }

    @PostMapping("/login/options")
    AuthService.Ceremony loginOptions(@RequestBody HandleRequest request) {
        return auth.loginOptions(request.handle());
    }

    @PostMapping("/login/verify")
    ResponseEntity<HandleBody> login(@RequestBody CeremonyResult result) {
        String credential = result.json();
        return signedIn(auth.login(result.flowId(), credential));
    }

    @PostMapping("/recover/options")
    AuthService.Ceremony recoverOptions(@RequestBody RecoverRequest request) {
        return auth.recoverOptions(request.handle(), request.code());
    }

    @PostMapping("/recover/verify")
    ResponseEntity<HandleBody> recover(@RequestBody CeremonyResult result) {
        String credential = result.json();
        return signedIn(auth.recover(result.flowId(), credential));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        auth.logout(request);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, sessions.expiredCookie().toString())
                .build();
    }

    private ResponseEntity<HandleBody> signedIn(AuthService.SignedIn signedIn) {
        return withCookie(sessions.cookie(signedIn.sessionToken()), new HandleBody(signedIn.handle()));
    }

    private static <T> ResponseEntity<T> withCookie(ResponseCookie cookie, T body) {
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(body);
    }
}
