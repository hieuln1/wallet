// nexxo-fp: 2e88975e
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.wallet.common.CurrentUser;
import app.wallet.support.TestUsers;
import app.wallet.support.TestUsers.TestUser;
import app.wallet.support.WalletTest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared helpers for the adversarial money tests. All tests share one database: use unique handles. */
@WalletTest
@AutoConfigureMockMvc
abstract class AttackBase {
    static final UUID SYSTEM = UUID.fromString("00000000-0000-0000-0000-000000000001");

    record Response(int status, JsonNode body) {
        String errorCode() {
            return body.path("error").path("code").asString();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired TestUsers users;
    @Autowired TransactionTemplate tx;

    TestUser user() {
        return users.create("m" + UUID.randomUUID().toString().replace("-", "").substring(0, 15));
    }

    /** A user with a handle of the caller's choosing (must be unique and match the handle rules). */
    TestUser user(String handle) {
        return users.create(handle);
    }

    static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static RequestPostProcessor as(TestUser user) {
        var principal = new CurrentUser(user.id(), user.handle());
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    Response get(TestUser user, String uri) {
        try {
            var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(uri).with(as(user))).andReturn().getResponse();
            return read(response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new Response(500, json.createObjectNode());
        }
    }

    /** Posts the raw JSON text, so that the tests control every byte of the body. */
    Response postRaw(TestUser user, String key, String rawBody) {
        return postRaw(user, key, rawBody, MediaType.APPLICATION_JSON);
    }

    Response postRaw(TestUser user, String key, String rawBody, MediaType type) {
        try {
            var request = post("/api/transfers")
                    .with(as(user))
                    .with(csrf())
                    .header("Origin", "http://localhost:8080")
                    .contentType(type)
                    .content(rawBody.getBytes(StandardCharsets.UTF_8));
            if (key != null) {
                request.header("Idempotency-Key", key);
            }
            var response = mvc.perform(request).andReturn().getResponse();
            return read(response.getStatus(), response.getContentAsString(StandardCharsets.UTF_8));
        } catch (Exception e) {
            // An unhandled exception in the controller is what a client sees as a 500.
            return new Response(500, json.createObjectNode().put("exception", String.valueOf(e)));
        }
    }

    Response send(TestUser user, String key, Map<String, ?> body) {
        return postRaw(user, key, json.writeValueAsString(body));
    }

    Response send(TestUser from, TestUser to, String amount) {
        return send(from, key(), body(to.handle(), amount));
    }

    private Response read(int status, String text) {
        try {
            return new Response(status, json.readTree(text.isEmpty() ? "{}" : text));
        } catch (Exception e) {
            return new Response(status, json.createObjectNode().put("unparsable", text));
        }
    }

    static Map<String, Object> body(String to, Object amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("to", to);
        body.put("amount", amount);
        return body;
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    static <T> List<T> inParallel(List<Callable<T>> tasks) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<T> results = new ArrayList<>();
            for (var future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        }
    }

    UUID account(TestUser user) {
        return jdbc.sql("SELECT id FROM accounts WHERE user_id = ?").param(user.id()).query(UUID.class).single();
    }

    long balance(TestUser user) {
        return jdbc.sql("SELECT balance FROM accounts WHERE user_id = ?").param(user.id()).query(Long.class).single();
    }

    long transfersSentBy(TestUser user) {
        return jdbc.sql("SELECT count(*) FROM transfers WHERE initiator_id = ? AND kind = 'transfer'")
                .param(user.id())
                .query(Long.class)
                .single();
    }

    long entriesOf(TestUser user) {
        return jdbc.sql("SELECT count(*) FROM entries WHERE account_id = ?")
                .param(account(user))
                .query(Long.class)
                .single();
    }

    long auditTransfers(TestUser user) {
        return jdbc.sql("SELECT count(*) FROM audit_events WHERE user_id = ? AND action = 'transfer'")
                .param(user.id())
                .query(Long.class)
                .single();
    }

    /**
     * Posts money straight into the ledger (a valid transfer row, two entries, two balances), so that a test can
     * give an account more than the $100 welcome grant. The ledger rules would refuse this (a user cannot start a
     * transfer from the system account), so the triggers are switched off for this transaction only; the tests
     * then prove the result with assertLedgerConsistent.
     */
    void move(UUID initiator, UUID from, UUID to, long amount) {
        tx.executeWithoutResult(status -> {
            jdbc.sql("SET LOCAL session_replication_role = replica").update();
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account,"
                            + " to_account, amount, note) VALUES (?, 'transfer', ?, ?, 'attack', ?, ?, ?, '')")
                    .params(id, initiator, "attack:" + id, from, to, amount)
                    .update();
            long fromBalance = jdbc.sql("UPDATE accounts SET balance = balance - ? WHERE id = ? RETURNING balance")
                    .params(amount, from)
                    .query(Long.class)
                    .single();
            long toBalance = jdbc.sql("UPDATE accounts SET balance = balance + ? WHERE id = ? RETURNING balance")
                    .params(amount, to)
                    .query(Long.class)
                    .single();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, ?)")
                    .params(id, from, -amount, fromBalance)
                    .update();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, ?)")
                    .params(id, to, amount, toBalance)
                    .update();
        });
    }

    void fund(TestUser user, long cents) {
        move(user.id(), SYSTEM, account(user), cents);
    }

    /** The same query as `gradlew reconcile`, plus the checks that reconcile does not make. */
    void assertLedgerConsistent() {
        assertThat(jdbc.sql("""
                        SELECT a.id FROM accounts a LEFT JOIN entries e ON e.account_id = a.id
                        GROUP BY a.id HAVING a.balance <> COALESCE(sum(e.amount), 0)""")
                        .query(UUID.class)
                        .list())
                .as("accounts whose cached balance differs from their entries (reconcile)")
                .isEmpty();
        assertThat(jdbc.sql("""
                        SELECT t.id FROM transfers t JOIN entries e ON e.transfer_id = t.id
                        GROUP BY t.id
                        HAVING count(*) <> 2
                            OR sum(e.amount) <> 0
                            OR coalesce(sum(e.amount) FILTER (WHERE e.account_id = t.from_account), 0) <> -t.amount
                            OR coalesce(sum(e.amount) FILTER (WHERE e.account_id = t.to_account), 0) <> t.amount""")
                        .query(UUID.class)
                        .list())
                .as("transfers whose entries are not exactly -amount from, +amount to")
                .isEmpty();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM (
                            SELECT balance_after, sum(amount) OVER (PARTITION BY account_id ORDER BY id) AS running
                            FROM entries) x WHERE balance_after <> running""")
                        .query(Long.class)
                        .single())
                .as("entries whose balance_after is not the running sum of the account")
                .isZero();
        assertThat(jdbc.sql("SELECT coalesce(sum(balance), 0) FROM accounts").query(Long.class).single())
                .as("all balances, system account included, add up to zero")
                .isZero();
    }
}
