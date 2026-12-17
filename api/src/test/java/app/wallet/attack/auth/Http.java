// nexxo-fp: 61035c26
package app.wallet.attack.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Raw HTTP against the running app, with full control of headers and body. */
final class Http {
    static final String ORIGIN = "http://localhost:8080";
    static final String SESSION = "__Host-session";

    record Reply(int status, String text, JsonNode body, List<String> setCookies, Map<String, List<String>> headers) {
        String errorCode() {
            return body.path("error").path("code").asString();
        }

        /** Token only (no cookie name) from the session Set-Cookie, or null. */
        String token() {
            return setCookies.stream()
                    .filter(c -> c.startsWith(SESSION + "="))
                    .map(c -> c.substring(SESSION.length() + 1, c.indexOf(';')))
                    .findFirst()
                    .orElse(null);
        }

        String cookie() {
            return token() == null ? null : SESSION + "=" + token();
        }

        String setCookie() {
            return setCookies.stream().filter(c -> c.startsWith(SESSION + "=")).findFirst().orElse(null);
        }
    }

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private final String base;

    Http(int port) {
        this.base = "http://localhost:" + port;
    }

    String json(Object value) {
        return json.writeValueAsString(value);
    }

    /** headers: a null value removes a default header. */
    Reply send(String method, String path, String body, Map<String, String> headers) {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        headers.forEach((k, v) -> {
            if (v != null) {
                request.header(k, v);
            }
        });
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            String text = response.body();
            JsonNode node;
            try {
                node = text.startsWith("{") ? json.readTree(text) : json.createObjectNode();
            } catch (RuntimeException e) {
                node = json.createObjectNode();
            }
            return new Reply(response.statusCode(), text, node, response.headers().allValues("set-cookie"),
                    response.headers().map());
        } catch (java.io.IOException | InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    Reply get(String path, String cookie) {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Cookie", cookie);
        return send("GET", path, null, headers);
    }

    Reply post(String path, Object body) {
        return post(path, body, Map.of());
    }

    /** JSON POST from our own origin; entries in extra override (or, if null, remove) the defaults. */
    Reply post(String path, Object body, Map<String, String> extra) {
        var headers = new LinkedHashMap<String, String>();
        headers.put("Content-Type", "application/json");
        headers.put("Origin", ORIGIN);
        headers.putAll(extra);
        return send("POST", path, body == null ? "" : body instanceof String s ? s : json(body), headers);
    }

    Reply post(String path, Object body, String cookie) {
        var extra = new LinkedHashMap<String, String>();
        extra.put("Cookie", cookie);
        return post(path, body, extra);
    }
}
