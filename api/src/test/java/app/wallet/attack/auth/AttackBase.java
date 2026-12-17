// nexxo-fp: d712848f
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** Shared helpers. Every concrete test class carries its own @WalletTest. */
abstract class AttackBase {
    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    Http http;

    /** A signed-up user. cookie is the full "__Host-session=..." header value. */
    record Account(String handle, AttackKey key, String cookie, String token, List<String> codes, UUID id) {}

    @BeforeEach
    void client() {
        http = new Http(port);
    }

    static String newHandle() {
        return "x" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    UUID userId(String handle) {
        return jdbc.sql("SELECT id FROM users WHERE handle = ?").param(handle).query(UUID.class).single();
    }

    // --- ceremonies ---

    Http.Reply registerOptions(String handle) {
        return http.post("/api/auth/register/options", Map.of("handle", handle));
    }

    Http.Reply loginOptions(String handle) {
        return http.post("/api/auth/login/options", Map.of("handle", handle));
    }

    Http.Reply recoverOptions(String handle, String code) {
        return http.post("/api/auth/recover/options", Map.of("handle", handle, "code", code));
    }

    static String flowId(Http.Reply options) {
        return options.body().path("flowId").asString();
    }

    static JsonNode publicKey(Http.Reply options) {
        return options.body().path("publicKey");
    }

    static Map<String, Object> answer(Http.Reply options, Object credential) {
        return Map.of("flowId", flowId(options), "credential", credential);
    }

    /** Answers register or recover options with a new passkey. */
    static Map<String, Object> attest(Http.Reply options, AttackKey key) {
        var pk = publicKey(options);
        return answer(options, key.create(
                pk.path("challenge").asString(), pk.path("rp").path("id").asString(), pk.path("user").path("id").asString()));
    }

    static Map<String, Object> sign(Http.Reply options, AttackKey key) {
        var pk = publicKey(options);
        return answer(options, key.get(pk.path("challenge").asString(), pk.path("rpId").asString()));
    }

    Account register(String handle) {
        var key = new AttackKey();
        var options = registerOptions(handle);
        assertThat(options.status()).isEqualTo(200);
        var reply = http.post("/api/auth/register/verify", attest(options, key));
        assertThat(reply.status()).isEqualTo(200);
        var codes = reply.body().path("recoveryCodes").valueStream().map(JsonNode::asString).toList();
        return new Account(handle, key, reply.cookie(), reply.token(), codes, userId(handle));
    }

    Http.Reply login(String handle, AttackKey key) {
        return http.post("/api/auth/login/verify", sign(loginOptions(handle), key));
    }

    Http.Reply recover(String handle, String code, AttackKey newKey) {
        var options = recoverOptions(handle, code);
        assertThat(options.status()).isEqualTo(200);
        return http.post("/api/auth/recover/verify", attest(options, newKey));
    }

    void assertInvalidCredentials(Http.Reply reply) {
        assertThat(reply.status()).as(reply.text()).isEqualTo(401);
        assertThat(reply.errorCode()).isEqualTo("invalid_credentials");
        assertThat(reply.cookie()).isNull();
    }

    boolean signedIn(String cookie) {
        return http.get("/api/me", cookie).status() == 200;
    }

    // --- concurrency ---

    /** Runs the tasks at the same instant and returns their results in order. */
    <T> List<T> together(List<Callable<T>> tasks) {
        var start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<T>> futures = new ArrayList<>();
            for (var task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) {
                results.add(future.get());
            }
            return results;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
