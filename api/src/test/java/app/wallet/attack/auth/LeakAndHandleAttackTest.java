// nexxo-fp: 039326fe
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Information leaks and handle tricks. */
@WalletTest
class LeakAndHandleAttackTest extends AttackBase {
    private static final Pattern INTERNALS = Pattern.compile(
            "Exception|\\bat [a-z]+\\.[a-z]|java\\.|jakarta\\.|org\\.|com\\.yubico|tools\\.jackson|stackTrace|\"trace\"|"
                    + "jdbc|postgres|mybatis|SQLState|Whitelabel|Tomcat|Spring",
            Pattern.CASE_INSENSITIVE);

    private List<Http.Reply> malformedRequests(String cookie) {
        var replies = new ArrayList<Http.Reply>();
        var json = Map.of("Content-Type", "application/json");
        for (String path : List.of("/api/auth/register/options", "/api/auth/register/verify", "/api/auth/login/options",
                "/api/auth/login/verify", "/api/auth/recover/options", "/api/auth/recover/verify")) {
            for (String body : List.of("", "{", "[]", "null", "\"x\"", "123", "{\"handle\":{\"a\":1}}", "{\"handle\":[1]}",
                    "{\"flowId\":{}}", "{\"flowId\":\"" + "9".repeat(36) + "\",\"credential\":1}",
                    "{\"flowId\":\"00000000-0000-0000-0000-000000000000\",\"credential\":\"x\"}",
                    "{\"flowId\":\"00000000-0000-0000-0000-000000000000\",\"credential\":{\"id\":1}}",
                    "{\"handle\":\"ab\\u0000cd\",\"code\":\"x\"}", "[" .repeat(5000))) {
                replies.add(http.post(path, body, json));
            }
            var wrongType = new java.util.LinkedHashMap<String, String>();
            wrongType.put("Content-Type", "text/plain");
            replies.add(http.post(path, "{\"handle\":\"abcd\"}", wrongType));
            var noType = new java.util.LinkedHashMap<String, String>();
            noType.put("Content-Type", null);
            replies.add(http.post(path, "{\"handle\":\"abcd\"}", noType));
        }
        return replies;
    }

    @Test
    void malformedRequestsNeverGiveServerErrorsOrInternals() {
        for (var reply : malformedRequests(null)) {
            assertThat(reply.status()).as(reply.text()).isBetween(400, 499);
            assertThat(reply.text()).doesNotContainPattern(INTERNALS);
        }
    }

    @Test
    void unsupportedContentTypeDoesNotUseTheStandardErrorBody() {
        var offenders = new ArrayList<String>();
        for (var reply : malformedRequests(null)) {
            if (reply.body().path("error").path("code").asString().isEmpty()) {
                offenders.add(reply.status() + " " + reply.text());
            }
        }

        assertThat(offenders).as("rejections without {error:{code,message}}").isEmpty();
    }

    @Test
    void nothingBeyondHealthIsExposed() {
        var alice = register(newHandle());
        List<String> paths = List.of("/actuator/info", "/actuator/env", "/actuator/beans", "/actuator/metrics",
                "/actuator/heapdump", "/actuator/threaddump", "/actuator/loggers", "/actuator/mappings", "/actuator/configprops",
                "/actuator/health/db", "/v3/api-docs", "/swagger-ui.html", "/h2-console",
                "/.env", "/application.properties", "/api/auth", "/api/test/whoami", "/WEB-INF/web.xml", "/%2e%2e/etc/passwd");
        for (String path : paths) {
            for (String cookie : new String[] {null, alice.cookie()}) {
                var reply = http.get(path, cookie);
                assertThat(reply.status()).as("%s cookie=%s", path, cookie != null).isIn(401, 404, 400);
                assertThat(reply.text()).as(path).doesNotContainPattern(INTERNALS);
            }
        }
        var health = http.get("/actuator/health", null);
        assertThat(health.status()).isEqualTo(200);
        assertThat(health.body().path("status").asString()).isEqualTo("UP");
        assertThat(health.body().propertyNames()).doesNotContain("components", "details"); // no database or disk details
    }

    @Test
    void directGetOfTheErrorPageGivesSignedInUsersAServerError() {
        var alice = register(newHandle());

        var reply = http.get("/error", alice.cookie());

        assertThat(reply.status()).as("GET /error while signed in: %s", reply.text()).isLessThan(500);
        assertThat(reply.text()).doesNotContainPattern(INTERNALS);
    }

    @Test
    void actuatorPagesBeyondHealthAreServedToSignedInUsers() {
        var alice = register(newHandle());

        for (String path : List.of("/actuator", "/actuator/health/liveness", "/actuator/health/readiness")) {
            assertThat(http.get(path, alice.cookie()).status()).as("GET %s while signed in", path).isIn(401, 404);
        }
    }

    @Test
    void successResponsesNeverContainSecretsOrHashes() {
        String handle = newHandle();
        var key = new AttackKey();
        var registerOptions = registerOptions(handle);
        var registered = http.post("/api/auth/register/verify", attest(registerOptions, key));
        String token = registered.token();
        String code = registered.body().path("recoveryCodes").path(0).asString();
        var login = login(handle, key);
        var loginOptions = loginOptions(handle);
        var recoverOptions = recoverOptions(handle, code);
        var me = http.get("/api/me", registered.cookie());
        var recipient = http.get("/api/recipients/" + handle, registered.cookie());

        List<String> secrets = List.of(token, sha256(token), sha256(code.replace("-", "")), code.replace("-", ""));
        for (var reply : List.of(registerOptions, loginOptions, recoverOptions, login, me, recipient)) {
            for (String secret : secrets) {
                assertThat(reply.text()).doesNotContain(secret);
            }
        }
        assertThat(registered.body().propertyNames()).containsExactlyInAnyOrder("handle", "recoveryCodes");
        assertThat(login.body().propertyNames()).containsExactly("handle");
        assertThat(registered.text()).doesNotContainIgnoringCase("hash").doesNotContain(token).doesNotContain(sha256(token));
        assertThat(recoverOptions.body().propertyNames()).containsExactlyInAnyOrder("flowId", "publicKey");
    }

    @Test
    void loginOptionsDoNotHandAnonymousCallersCredentialIds() {
        var alice = register(newHandle());

        var known = loginOptions(alice.handle());
        var unknown = loginOptions(newHandle());

        assertThat(known.body().path("publicKey").path("allowCredentials").size())
                .as("credential ids sent to an anonymous caller who only knows a handle")
                .isEqualTo(unknown.body().path("publicKey").path("allowCredentials").size());
    }

    @Test
    void unicodeLookalikesAndOddCharactersAreNotHandles() {
        for (String handle : List.of("аlice123", "ａｌｉｃｅ", "alice​", "​alice", "ali\u0000ce", "ali\nce", "ali ce", "alice x",
                "İstanbul", "café", "😀😀😀", "ǅabc", "ａbc", "ab", "a".repeat(21), "Ａbcd")) {
            var reply = registerOptions(handle);
            assertThat(reply.status()).as("handle %s", handle.replace("\u0000", "\\0")).isEqualTo(400);
            assertThat(reply.errorCode()).isEqualTo("invalid_input");
        }
    }

    @Test
    void theKelvinSignIsNotTheLetterK() {
        String ascii = "k" + newHandle().substring(1, 10);
        var alice = register(ascii);
        String kelvin = "\u212A" + ascii.substring(1); // KELVIN SIGN lower-cases to ascii k

        for (var reply : List.of(registerOptions(kelvin), loginOptions(kelvin),
                recoverOptions(kelvin, alice.codes().getFirst()))) {
            assertThat(reply.status()).as(reply.text()).isEqualTo(400);
            assertThat(reply.errorCode()).isEqualTo("invalid_input");
        }
        assertThat(count("SELECT count(*) FROM users WHERE handle = ?", ascii)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM users WHERE handle !~ '^[a-z0-9_]{3,20}$'")).isZero();
        assertThat(login(ascii, alice.key()).status()).isEqualTo(200);
    }

    @Test
    void caseAndPaddingVariantsOfATakenHandleAreTaken() {
        var alice = register(newHandle());

        for (String variant : List.of(alice.handle().toUpperCase(), " " + alice.handle(), alice.handle() + "\n", "\t" + alice.handle().toUpperCase() + " ")) {
            assertThat(registerOptions(variant).status()).as(variant).isEqualTo(409);
        }
    }

    @Test
    void eightParallelSignUpsOfOneHandleCreateOneAccount() {
        String handle = newHandle();
        var verifies = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 8; i++) {
            verifies.add(attest(registerOptions(handle), new AttackKey()));
        }

        List<Callable<Http.Reply>> tasks = IntStream.range(0, 8)
                .<Callable<Http.Reply>>mapToObj(i -> () -> http.post("/api/auth/register/verify", verifies.get(i)))
                .toList();
        var replies = together(tasks);

        assertThat(replies.stream().filter(r -> r.status() == 200)).hasSize(1);
        assertThat(replies.stream().filter(r -> r.status() != 200)).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(409);
            assertThat(r.errorCode()).isEqualTo("handle_taken");
            assertThat(r.setCookies()).isEmpty();
        });
        var id = userId(handle);
        assertThat(count("SELECT count(*) FROM passkeys WHERE user_id = ?", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM recovery_codes WHERE user_id = ?", id)).isEqualTo(10);
        assertThat(count("SELECT count(*) FROM accounts WHERE user_id = ?", id)).isEqualTo(1);
    }
}
