// nexxo-fp: cbc350b1
package app.wallet.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Plain HTTP calls against the running application. */
class Api {
    static final String ORIGIN = "http://localhost:8080";

    record Reply(int status, JsonNode body, List<String> setCookies) {
        String errorCode() {
            return body.path("error").path("code").asString();
        }

        /** "__Host-session=..." from Set-Cookie, ready for the Cookie header. */
        String cookie() {
            return setCookies.stream()
                    .filter(c -> c.startsWith("__Host-session="))
                    .map(c -> c.substring(0, c.indexOf(';')))
                    .findFirst()
                    .orElse(null);
        }
    }

    /** A signed-up user: their handle, passkey, session and recovery codes. */
    record Account(String handle, SoftAuthenticator key, String cookie, List<String> recoveryCodes) {}

    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String base;

    Api(int port) {
        this.base = "http://localhost:" + port;
    }

    static String newHandle() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    Reply get(String path, String cookie) {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET(), cookie);
    }

    Reply post(String path, Object body) {
        return post(path, body, null, ORIGIN);
    }

    Reply post(String path, Object body, String cookie) {
        return post(path, body, cookie, ORIGIN);
    }

    Reply post(String path, Object body, String cookie, String origin) {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : json.writeValueAsString(body)));
        if (origin != null) {
            request.header("Origin", origin);
        }
        return send(request, cookie);
    }

    private Reply send(HttpRequest.Builder request, String cookie) {
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        try {
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            var text = response.body();
            var body = text.startsWith("{") ? json.readTree(text) : json.createObjectNode();
            return new Reply(response.statusCode(), body, response.headers().allValues("set-cookie"));
        } catch (java.io.IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- ceremonies ---

    static Map<String, Object> answer(Reply options, Object credential) {
        return Map.of("flowId", options.body().path("flowId").asString(), "credential", credential);
    }

    /** Answers register or recover options with a new passkey. */
    static Map<String, Object> attest(Reply options, SoftAuthenticator key) {
        var publicKey = options.body().path("publicKey");
        return answer(options, key.create(
                publicKey.path("challenge").asString(),
                publicKey.path("rp").path("id").asString(),
                publicKey.path("user").path("id").asString()));
    }

    static Map<String, Object> sign(Reply options, SoftAuthenticator key) {
        var publicKey = options.body().path("publicKey");
        return answer(options, key.get(publicKey.path("challenge").asString(), publicKey.path("rpId").asString()));
    }

    Reply registerOptions(String handle) {
        return post("/api/auth/register/options", Map.of("handle", handle));
    }

    Reply loginOptions(String handle) {
        return post("/api/auth/login/options", Map.of("handle", handle));
    }

    Reply recoverOptions(String handle, String code) {
        return post("/api/auth/recover/options", Map.of("handle", handle, "code", code));
    }

    Account register(String handle) {
        var key = new SoftAuthenticator();
        var options = registerOptions(handle);
        assertThat(options.status()).isEqualTo(200);
        var reply = post("/api/auth/register/verify", attest(options, key));
        assertThat(reply.status()).isEqualTo(200);
        var codes = reply.body().path("recoveryCodes").valueStream().map(JsonNode::asString).toList();
        return new Account(reply.body().path("handle").asString(), key, reply.cookie(), codes);
    }

    Reply login(String handle, SoftAuthenticator key) {
        return post("/api/auth/login/verify", sign(loginOptions(handle), key));
    }
}
