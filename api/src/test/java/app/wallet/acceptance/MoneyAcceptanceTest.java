// nexxo-fp: 59ae3c4d
package app.wallet.acceptance;

import static app.wallet.acceptance.Api.handle;
import static app.wallet.acceptance.Api.inParallel;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.wallet.support.TestUsers;
import app.wallet.support.TestUsers.TestUser;
import app.wallet.support.WalletTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** Design section 7: the money rules, over HTTP, checked against the schema. */
@WalletTest
// Rate limits would reject the bursts below. The larger pool lets more requests reach the database at once.
@TestPropertySource(properties = {"wallet.rate-limit.enabled=false", "spring.datasource.hikari.maximum-pool-size=30"})
class MoneyAcceptanceTest {
    @Value("${local.server.port}") int port;
    @Autowired TestUsers users;
    @Autowired JdbcClient jdbc;

    Api api;
    LedgerRows ledger;

    @BeforeEach
    void setUp() {
        api = new Api(port);
        ledger = new LedgerRows(jdbc);
    }

    private TestUser user(String prefix) {
        return users.create(handle(prefix));
    }

    @Test
    void sendMovesExactlyTheAmount() {
        var a = user("a");
        var b = user("b");

        var result = api.transfer(a.cookieHeader(), b.handle(), 1250).expect(200).json();

        assertThat(result.path("balance").asString()).isEqualTo("8750");
        assertThat(result.path("transfer").path("balanceAfter").asString()).isEqualTo("8750");
        assertThat(result.path("transfer").path("amount").asString()).isEqualTo("1250");
        assertThat(result.path("transfer").path("direction").asString()).isEqualTo("out");
        assertThat(result.path("transfer").path("counterparty").asString()).isEqualTo(b.handle());
        assertThat(api.balance(a.cookieHeader())).isEqualTo("8750");
        assertThat(api.balance(b.cookieHeader())).isEqualTo("11250");
        ledger.assertConsistent(List.of(a.id(), b.id()));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_events WHERE user_id = ?").param(a.id()).query(Long.class).single())
                .as("audit events of the sender")
                .isPositive();
    }

    @Test
    void parallelSendsNeverOverdraw() {
        var a = user("a");
        var b = user("b");
        List<Callable<Api.Response>> sends = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            sends.add(() -> api.transfer(a.cookieHeader(), b.handle(), 1000));
        }

        var responses = inParallel(sends);

        assertThat(responses).filteredOn(r -> r.status() == 200).hasSize(10);
        assertThat(responses).filteredOn(r -> r.status() != 200).hasSize(40).allSatisfy(
                r -> r.expectError(422, "insufficient_funds"));
        assertThat(api.balance(a.cookieHeader())).isEqualTo("0");
        assertThat(api.balance(b.cookieHeader())).isEqualTo("20000");
        assertThat(ledger.transfersSentBy(a.id())).isEqualTo(10);
        ledger.assertConsistent(List.of(a.id(), b.id()));
    }

    @Test
    void opposingSendsDoNotDeadlock() {
        var a = user("a");
        var b = user("b");
        List<Callable<Api.Response>> sends = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            sends.add(() -> api.transfer(a.cookieHeader(), b.handle(), 100));
            sends.add(() -> api.transfer(b.cookieHeader(), a.handle(), 50));
        }

        assertThat(inParallel(sends)).allSatisfy(r -> r.expect(200));

        assertThat(api.balance(a.cookieHeader())).isEqualTo("5000");
        assertThat(api.balance(b.cookieHeader())).isEqualTo("15000");
        ledger.assertConsistent(List.of(a.id(), b.id()));
    }

    @Test
    void sameKeyTwentyTimesMovesOnce() {
        var a = user("a");
        var b = user("b");
        String key = UUID.randomUUID().toString();
        var body = Map.of("to", b.handle(), "amount", "1000", "note", "rent");
        List<Callable<Api.Response>> sends = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            sends.add(() -> api.transfer(a.cookieHeader(), key, body));
        }

        var responses = inParallel(sends);

        assertThat(responses).allSatisfy(r -> r.expect(200));
        assertThat(responses.stream().map(Api.Response::json).distinct()).as("distinct response bodies").hasSize(1);
        assertThat(ledger.transfersSentBy(a.id())).isEqualTo(1);
        assertThat(api.balance(a.cookieHeader())).isEqualTo("9000");
        assertThat(api.balance(b.cookieHeader())).isEqualTo("11000");
        ledger.assertConsistent(List.of(a.id(), b.id()));
    }

    @Test
    void lateRetryReturnsTheOriginalResult() {
        var a = user("a");
        var b = user("b");
        String key = UUID.randomUUID().toString();
        var body = Map.of("to", b.handle(), "amount", "1000");
        var first = api.transfer(a.cookieHeader(), key, body).expect(200).json();
        api.transfer(a.cookieHeader(), b.handle(), 2000).expect(200);

        var retry = api.transfer(a.cookieHeader(), key, body).expect(200).json();

        assertThat(retry.path("transfer")).isEqualTo(first.path("transfer"));
        assertThat(api.balance(a.cookieHeader())).isEqualTo("7000");
        assertThat(ledger.transfersSentBy(a.id())).isEqualTo(2);
    }

    @Test
    void sameKeyWithADifferentBodyIsRefused() {
        var a = user("a");
        var b = user("b");
        var c = user("c");
        String key = UUID.randomUUID().toString();
        api.transfer(a.cookieHeader(), key, Map.of("to", b.handle(), "amount", "1000", "note", "x")).expect(200);

        for (var changed : List.of(
                Map.of("to", b.handle(), "amount", "1001", "note", "x"),
                Map.of("to", c.handle(), "amount", "1000", "note", "x"),
                Map.of("to", b.handle(), "amount", "1000", "note", "y"))) {
            api.transfer(a.cookieHeader(), key, changed).expectError(422, "idempotency_mismatch");
        }

        assertThat(ledger.transfersSentBy(a.id())).isEqualTo(1);
        assertThat(api.balance(a.cookieHeader())).isEqualTo("9000");
        assertThat(api.balance(c.cookieHeader())).isEqualTo("10000");
    }

    @Test
    void retryWithADifferentSpellingOfTheHandleIsTheSameRequest() {
        var a = user("a");
        var b = user("b");
        String key = UUID.randomUUID().toString();
        api.transfer(a.cookieHeader(), key, Map.of("to", b.handle(), "amount", "100")).expect(200);

        api.transfer(a.cookieHeader(), key, Map.of("to", " " + b.handle().toUpperCase() + " ", "amount", "100"))
                .expect(200);

        assertThat(ledger.transfersSentBy(a.id())).isEqualTo(1);
    }

    @Test
    void twoUsersMayUseTheSameKey() {
        var a = user("a");
        var b = user("b");
        String key = UUID.randomUUID().toString();

        api.transfer(a.cookieHeader(), key, Map.of("to", b.handle(), "amount", "100")).expect(200);
        api.transfer(b.cookieHeader(), key, Map.of("to", a.handle(), "amount", "300")).expect(200);

        assertThat(api.balance(a.cookieHeader())).isEqualTo("10200");
        assertThat(api.balance(b.cookieHeader())).isEqualTo("9800");
    }

    @Test
    void aFailedTransferDoesNotUseUpTheKey() {
        var a = user("a");
        var b = user("b");
        String key = UUID.randomUUID().toString();
        api.transfer(a.cookieHeader(), key, Map.of("to", b.handle(), "amount", "10001"))
                .expectError(422, "insufficient_funds");
        assertThat(ledger.transfersSentBy(a.id())).isZero();

        api.transfer(a.cookieHeader(), key, Map.of("to", b.handle(), "amount", "10000")).expect(200);

        assertThat(api.balance(a.cookieHeader())).isEqualTo("0");
    }

    @Test
    void invalidRequestsMoveNothing() {
        var a = user("a");
        var b = user("b");
        List<Object> bodies = new ArrayList<>();
        for (String amount : List.of("0", "-5", "1000001", "1.5", "12.50", "1e3", "1,000", " 5 ", "05", "", "99999999999999999999")) {
            bodies.add(Map.of("to", b.handle(), "amount", amount));
        }
        bodies.add("{\"to\":\"" + b.handle() + "\",\"amount\":12.5}");
        bodies.add(Map.of("to", b.handle()));
        bodies.add(Map.of("amount", "100"));
        bodies.add(Map.of("to", a.handle(), "amount", "100"));
        bodies.add(Map.of("to", " " + a.handle().toUpperCase() + " ", "amount", "100"));
        bodies.add(Map.of("to", b.handle(), "amount", "100", "note", "n".repeat(141)));
        bodies.add("not json");

        for (Object body : bodies) {
            var response = api.transfer(a.cookieHeader(), UUID.randomUUID().toString(), body);
            assertThat(response.status()).as("%s -> %s", body, response.body()).isEqualTo(400);
            assertThat(response.errorCode()).as("%s", body).isEqualTo("invalid_input");
        }
        var valid = Map.of("to", b.handle(), "amount", "100");
        api.post("/api/transfers", a.cookieHeader(), valid).expectError(400, "invalid_input"); // no Idempotency-Key
        api.transfer(a.cookieHeader(), "not-a-uuid", valid).expectError(400, "invalid_input");
        api.transfer(a.cookieHeader(), handle("no"), 100).expectError(404, "recipient_not_found");

        assertThat(ledger.transfersSentBy(a.id())).isZero();
        assertThat(api.balance(a.cookieHeader())).isEqualTo("10000");
    }

    @Test
    void limitsAreInclusive() {
        var a = user("a");
        var b = user("b");

        // $10,000.00 is a valid amount; a new user just cannot afford it.
        api.transfer(a.cookieHeader(), b.handle(), 1_000_000).expectError(422, "insufficient_funds");
        api.transfer(a.cookieHeader(), b.handle(), 1).expect(200);
        api.transfer(a.cookieHeader(), UUID.randomUUID().toString(),
                        Map.of("to", b.handle(), "amount", "1", "note", "n".repeat(140)))
                .expect(200);

        assertThat(api.balance(a.cookieHeader())).isEqualTo("9998");
    }

    @Test
    void randomSequencesStayBalanced() {
        long seed = 20261216L;
        System.out.println("randomSequencesStayBalanced seed=" + seed);
        var random = new Random(seed);
        List<TestUser> people = new ArrayList<>();
        Map<UUID, Long> expected = new HashMap<>();
        for (int i = 0; i < 5; i++) {
            var person = user("r" + i);
            people.add(person);
            expected.put(person.id(), 10_000L);
        }

        for (int i = 0; i < 500; i++) {
            var from = people.get(random.nextInt(people.size()));
            var to = people.get((people.indexOf(from) + 1 + random.nextInt(people.size() - 1)) % people.size());
            long amount = 1 + random.nextInt(8_000);
            boolean affordable = expected.get(from.id()) >= amount;

            var response = api.transfer(from.cookieHeader(), to.handle(), amount);

            if (affordable) {
                response.expect(200);
                expected.merge(from.id(), -amount, Long::sum);
                expected.merge(to.id(), amount, Long::sum);
            } else {
                response.expectError(422, "insufficient_funds");
            }
        }

        for (var person : people) {
            assertThat(api.balance(person.cookieHeader())).isEqualTo(Long.toString(expected.get(person.id())));
        }
        assertThat(expected.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(50_000);
        ledger.assertConsistent(people.stream().map(TestUser::id).toList());
    }

    @Test
    void ledgerIsAppendOnly() {
        var a = user("a");
        var b = user("b");
        api.transfer(a.cookieHeader(), b.handle(), 100).expect(200);

        // The triggers fire per row, so each statement must match at least one row to prove anything.
        Map<String, String> rows = Map.of(
                "transfers", "initiator_id = ?",
                "entries", "transfer_id IN (SELECT id FROM transfers WHERE initiator_id = ?)",
                "audit_events", "user_id = ?");
        rows.forEach((table, where) -> {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table + " WHERE " + where).param(a.id()).query(Long.class).single())
                    .as("rows in %s", table)
                    .isPositive();
            String column = table.equals("audit_events") ? "action" : "amount";
            assertThatThrownBy(() -> jdbc.sql("UPDATE " + table + " SET " + column + " = " + column + " WHERE " + where)
                            .param(a.id())
                            .update())
                    .as("UPDATE %s", table)
                    .hasStackTraceContaining("append only");
            assertThatThrownBy(() -> jdbc.sql("DELETE FROM " + table + " WHERE " + where).param(a.id()).update())
                    .as("DELETE %s", table)
                    .hasStackTraceContaining("append only");
        });
    }
}
