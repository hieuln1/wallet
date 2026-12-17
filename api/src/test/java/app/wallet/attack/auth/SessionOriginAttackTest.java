// nexxo-fp: efc2169e
package app.wallet.attack.auth;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.WalletTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Attacks on sessions, cookies and the Origin check. All of these are expected to hold. */
@WalletTest
class SessionOriginAttackTest extends AttackBase {
    private static final String ATTACKER_TOKEN = "A".repeat(43);

    private Map<String, String> headers(String name, String value) {
        var m = new LinkedHashMap<String, String>();
        m.put(name, value);
        return m;
    }

    @Test
    void forgedTruncatedAndMangledCookiesAreRejected() {
        var alice = register(newHandle());
        String t = alice.token();
        List<String> cookies = List.of(
                Http.SESSION + "=" + t.substring(0, t.length() - 1),
                Http.SESSION + "=" + t + "A",
                Http.SESSION + "=" + t.toLowerCase(),
                Http.SESSION + "=" + t.toUpperCase(),
                Http.SESSION + "=" + t.substring(1),
                Http.SESSION + "=",
                Http.SESSION + "=\"" + t + "\"x",
                Http.SESSION + "=" + sha256(t),
                "__host-session=" + t,
                "session=" + t,
                "__Secure-session=" + t,
                Http.SESSION + "x=" + t,
                " " + Http.SESSION + "=" + t.substring(0, 20),
                Http.SESSION + "=" + "A".repeat(3000));
        for (String cookie : cookies) {
            var reply = http.get("/api/me", cookie);
            assertThat(reply.status()).as(cookie.length() > 80 ? "long" : cookie).isEqualTo(401);
            assertThat(reply.errorCode()).isEqualTo("unauthenticated");
        }
        assertThat(signedIn(alice.cookie())).isTrue();
    }

    @Test
    void theFirstOfTwoSessionCookiesDecides() {
        var alice = register(newHandle());

        assertThat(http.get("/api/me", Http.SESSION + "=" + ATTACKER_TOKEN + "; " + alice.cookie()).status()).isEqualTo(401);
        assertThat(http.get("/api/me", alice.cookie() + "; " + Http.SESSION + "=" + ATTACKER_TOKEN).status()).isEqualTo(200);
    }

    @Test
    void theStoredHashIsNotAUsableCookie() {
        var alice = register(newHandle());
        String hash = jdbc.sql("SELECT token_hash FROM sessions WHERE user_id = ?").param(alice.id()).query(String.class).single();

        assertThat(hash).isNotEqualTo(alice.token()).isEqualTo(sha256(alice.token()));
        assertThat(http.get("/api/me", Http.SESSION + "=" + hash).status()).isEqualTo(401);
    }

    @Test
    void aSessionChosenByTheClientIsNeverAdopted() {
        // Fixation: the attacker plants a known cookie, then the victim signs in / up / recovers.
        var alice = register(newHandle());
        String planted = Http.SESSION + "=" + ATTACKER_TOKEN;
        var loginReply = http.post("/api/auth/login/verify", sign(loginOptions(alice.handle()), alice.key()), planted);
        String fresh = newHandle();
        var registerReply = http.post("/api/auth/register/verify", attest(registerOptions(fresh), new AttackKey()), planted);
        var recoverReply = http.post("/api/auth/recover/verify",
                attest(recoverOptions(alice.handle(), alice.codes().getFirst()), new AttackKey()), planted);

        for (var reply : List.of(loginReply, registerReply, recoverReply)) {
            assertThat(reply.status()).isEqualTo(200);
            assertThat(reply.token()).isNotNull().isNotEqualTo(ATTACKER_TOKEN);
        }
        assertThat(http.get("/api/me", planted).status()).isEqualTo(401);
        assertThat(count("SELECT count(*) FROM sessions WHERE token_hash = ?", sha256(ATTACKER_TOKEN))).isZero();
    }

    @Test
    void everySessionCookieIsHostOnlySecureHttpOnlyLax() {
        var alice = register(newHandle());
        var login = login(alice.handle(), alice.key());
        var recovered = recover(alice.handle(), alice.codes().getFirst(), new AttackKey());
        var logout = http.post("/api/auth/logout", null, login.cookie());

        for (var reply : List.of(login, recovered, logout)) {
            assertThat(reply.setCookies()).singleElement().asString()
                    .startsWith("__Host-session=")
                    .contains("; Path=/", "; Secure", "; HttpOnly", "; SameSite=Lax")
                    .doesNotContain("Domain");
        }
        assertThat(login.setCookie()).contains("Max-Age=604800");
        assertThat(logout.setCookie()).contains("Max-Age=0").startsWith("__Host-session=;");
    }

    @Test
    void sessionLifetimeIsSevenDaysAndDoesNotSlide() {
        var alice = register(newHandle());
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ? AND expires_at BETWEEN now() + interval '6 days 23 hours' "
                        + "AND now() + interval '7 days'", alice.id()))
                .isEqualTo(1);
        jdbc.sql("UPDATE sessions SET expires_at = now() + interval '1 hour' WHERE user_id = ?").param(alice.id()).update();
        for (int i = 0; i < 3; i++) {
            assertThat(signedIn(alice.cookie())).isTrue();
        }

        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ? AND expires_at <= now() + interval '1 hour'", alice.id()))
                .isEqualTo(1);
    }

    @Test
    void anExpiredSessionStopsWorkingTheMomentItExpires() throws Exception {
        var alice = register(newHandle());
        jdbc.sql("UPDATE sessions SET expires_at = now() + interval '1500 milliseconds' WHERE user_id = ?").param(alice.id()).update();
        assertThat(signedIn(alice.cookie())).isTrue();

        Thread.sleep(1700);

        assertThat(signedIn(alice.cookie())).isFalse();
        assertThat(http.post("/api/transfers", Map.of(), alice.cookie()).status()).isEqualTo(401);
    }

    @Test
    void logoutDeletesTheRowAndOnlyThatSession() {
        var alice = register(newHandle());
        var other = login(alice.handle(), alice.key());

        var reply = http.post("/api/auth/logout", null, alice.cookie());

        assertThat(reply.status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM sessions WHERE token_hash = ?", sha256(alice.token()))).isZero();
        assertThat(signedIn(alice.cookie())).isFalse();
        assertThat(signedIn(other.cookie())).isTrue();
        assertThat(http.post("/api/auth/logout", null, alice.cookie()).status()).isEqualTo(204); // replay is harmless
        assertThat(http.post("/api/auth/logout", null, Http.SESSION + "=" + ATTACKER_TOKEN).status()).isEqualTo(204);
        assertThat(signedIn(other.cookie())).isTrue();
    }

    @Test
    void nothingChangesStateOnAGet() {
        var alice = register(newHandle());
        long challenges = count("SELECT count(*) FROM challenges");
        long sessions = count("SELECT count(*) FROM sessions WHERE user_id = ?", alice.id());
        List<String> paths = List.of("/api/auth/logout", "/api/auth/login/options", "/api/auth/register/options",
                "/api/auth/recover/options", "/api/auth/login/verify", "/api/auth/register/verify",
                "/api/auth/recover/verify", "/api/transfers", "/api/me");

        for (String path : paths) {
            var reply = http.get(path + "?handle=" + alice.handle(), alice.cookie());
            assertThat(reply.setCookies()).as(path).isEmpty();
        }

        assertThat(signedIn(alice.cookie())).isTrue();
        assertThat(count("SELECT count(*) FROM challenges")).isEqualTo(challenges);
        assertThat(count("SELECT count(*) FROM sessions WHERE user_id = ?", alice.id())).isEqualTo(sessions);
        assertThat(http.get("/api/auth/logout", alice.cookie()).status()).isGreaterThanOrEqualTo(400);
    }

    @Test
    void everyWritingMethodNeedsTheExactOrigin() {
        var alice = register(newHandle());
        List<String> origins = new java.util.ArrayList<>(List.of("null", "https://evil.example", "HTTP://LOCALHOST:8080",
                "http://LOCALHOST:8080", "http://localhost:8080/", "https://localhost:8080", "http://localhost",
                "http://localhost:8081", "http://127.0.0.1:8080", "http://[::1]:8080", "http://localhost:8080.evil.example",
                "http://evil.example@localhost:8080", ""));
        origins.add(null);
        List<String> paths = List.of("/api/auth/logout", "/api/auth/login/options", "/api/auth/register/options",
                "/api/auth/recover/options", "/api/auth/login/verify", "/api/auth/register/verify",
                "/api/auth/recover/verify", "/api/transfers", "/api/me", "/api/recipients/someone", "/actuator/health",
                "/api/nothing-here", "/");
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            for (String path : paths) {
                for (String origin : origins) {
                    var h = new LinkedHashMap<String, String>();
                    h.put("Cookie", alice.cookie());
                    h.put("Content-Type", "application/json");
                    h.put("Origin", origin);
                    var reply = http.send(method, path, "{}", h);
                    assertThat(reply.status()).as("%s %s Origin=%s", method, path, origin).isEqualTo(403);
                    assertThat(reply.errorCode()).isEqualTo("forbidden_origin");
                }
            }
        }
        assertThat(signedIn(alice.cookie())).isTrue();
    }

    @Test
    void traceIsNeverProcessed() {
        var alice = register(newHandle());
        var h = new LinkedHashMap<String, String>();
        h.put("Cookie", alice.cookie());
        h.put("Origin", Http.ORIGIN);

        assertThat(http.send("TRACE", "/api/me", null, h).status()).isEqualTo(405);
    }

    @Test
    void theExactOriginIsAccepted() {
        assertThat(registerOptions(newHandle()).status()).isEqualTo(200);
    }

    @Test
    void methodOverrideHeadersAreIgnored() {
        var alice = register(newHandle());
        var h = new LinkedHashMap<String, String>();
        h.put("Cookie", alice.cookie());
        h.put("X-HTTP-Method-Override", "POST");
        h.put("X-Method-Override", "POST");

        var reply = http.send("GET", "/api/auth/logout", null, h);

        assertThat(reply.status()).isGreaterThanOrEqualTo(400);
        assertThat(signedIn(alice.cookie())).isTrue();
    }

    @Test
    void responsesCarryingSecretsAreNotCacheable() {
        var key = new AttackKey();
        var reply = http.post("/api/auth/register/verify", attest(registerOptions(newHandle()), key));

        assertThat(reply.headers().get("cache-control")).singleElement().asString().contains("no-store");
        assertThat(reply.headers().get("x-content-type-options")).containsExactly("nosniff");
    }
}
