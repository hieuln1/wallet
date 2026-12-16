// nexxo-fp: 317870bd
package app.wallet.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** A plain HTTP client for the wallet API, built from contracts/openapi.yaml only. */
final class Api {
    static final String ORIGIN = "http://localhost:8080";
    private static final ObjectMapper JSON = new ObjectMapper();

    record Response(int status, String body, List<String> setCookies) {
        JsonNode json() {
            return JSON.readTree(body);
        }

        String text(String field) {
            return json().path(field).asString();
        }

        /** The value of error.code, or "" if the body is not an API error. */
        String errorCode() {
            return body.isBlank() ? "" : json().path("error").path("code").asString("");
        }

        Response expect(int expected) {
            assertThat(status).as("status, body: %s", body).isEqualTo(expected);
            return this;
        }

        Response expectError(int expectedStatus, String code) {
            expect(expectedStatus);
            assertThat(errorCode()).as("error.code, body: %s", body).isEqualTo(code);
            return this;
        }

        /** The "name=value" pair of the session cookie, ready for a Cookie header. */
        String sessionCookie() {
            return setSessionCookie().split(";", 2)[0];
        }

        String setSessionCookie() {
            return setCookies.stream()
                    .filter(c -> c.startsWith("__Host-session="))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no __Host-session cookie, status " + status + ": " + body));
        }
    }

    private final HttpClient client = HttpClient.newHttpClient();
    private final String base;

    Api(int port) {
        this.base = "http://localhost:" + port;
    }

    Response get(String path, String cookie) {
        return send(request(path, cookie).GET());
    }

    Response post(String path, String cookie, Object body) {
        return post(path, cookie, body, ORIGIN, Map.of());
    }

    /** A null origin sends no Origin header. */
    Response post(String path, String cookie, Object body, String origin, Map<String, String> headers) {
        var publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : JSON.writeValueAsString(body));
        var request = request(path, cookie).POST(publisher).header("Content-Type", "application/json");
        if (origin != null) {
            request.header("Origin", origin);
        }
        headers.forEach(request::header);
        return send(request);
    }

    Response transfer(String cookie, String key, Object body) {
        return post("/api/transfers", cookie, body, ORIGIN, Map.of("Idempotency-Key", key));
    }

    Response transfer(String cookie, String to, long cents) {
        return transfer(cookie, UUID.randomUUID().toString(), Map.of("to", to, "amount", Long.toString(cents)));
    }

    String balance(String cookie) {
        return get("/api/me", cookie).expect(200).text("balance");
    }

    private HttpRequest.Builder request(String path, String cookie) {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(java.time.Duration.ofSeconds(60));
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        return request;
    }

    private Response send(HttpRequest.Builder request) {
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers().allValues("set-cookie"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A handle no other test uses, at most 20 characters. */
    static String handle(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Releases all calls at the same moment and returns their results in order. */
    static <T> List<T> inParallel(List<Callable<T>> calls) {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (var call : calls) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get(120, TimeUnit.SECONDS));
            }
            return results;
        } catch (InterruptedException | ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new AssertionError("parallel call failed", e);
        }
    }
}
