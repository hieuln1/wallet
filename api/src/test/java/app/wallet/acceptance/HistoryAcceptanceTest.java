// nexxo-fp: a196d6aa
package app.wallet.acceptance;

import static app.wallet.acceptance.Api.handle;
import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** Balance, recipient lookup and history as the contract describes them. */
@WalletTest
@TestPropertySource(properties = {"wallet.rate-limit.enabled=false", "spring.datasource.hikari.maximum-pool-size=30"})
class HistoryAcceptanceTest {
    @Value("${local.server.port}") int port;
    @Autowired TestUsers users;

    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(port);
    }

    @Test
    void newUserHasAHundredDollarsFromNexxo() {
        var a = users.create(handle("a"));

        var me = api.get("/api/me", a.cookieHeader()).expect(200);
        assertThat(me.text("handle")).isEqualTo(a.handle());
        assertThat(me.text("balance")).isEqualTo("10000");

        var items = api.get("/api/transfers", a.cookieHeader()).expect(200).json().path("items");
        assertThat(items.size()).isEqualTo(1);
        assertItem(items.get(0), "in", "Nexxo", "10000", "10000");
    }

    @Test
    void recipientLookupIsNormalised() {
        var a = users.create(handle("a"));
        var b = users.create(handle("b"));

        assertThat(api.get("/api/recipients/" + b.handle().toUpperCase(), a.cookieHeader()).expect(200).text("handle"))
                .isEqualTo(b.handle());
        api.get("/api/recipients/" + handle("no"), a.cookieHeader()).expectError(404, "recipient_not_found");
    }

    @Test
    void bothSidesSeeTheTransfer() {
        var a = users.create(handle("a"));
        var b = users.create(handle("b"));
        var sent = api.transfer(a.cookieHeader(), UUID.randomUUID().toString(),
                        Map.of("to", b.handle(), "amount", "1250", "note", "lunch"))
                .expect(200)
                .json()
                .path("transfer");

        var mine = api.get("/api/transfers", a.cookieHeader()).expect(200).json().path("items").get(0);
        var theirs = api.get("/api/transfers", b.cookieHeader()).expect(200).json().path("items").get(0);

        assertItem(mine, "out", b.handle(), "1250", "8750");
        assertItem(theirs, "in", a.handle(), "1250", "11250");
        assertThat(mine).isEqualTo(sent);
        assertThat(theirs.path("id")).isEqualTo(mine.path("id"));
        assertThat(mine.path("note").asString()).isEqualTo("lunch");
        assertThat(theirs.path("note").asString()).isEqualTo("lunch");
        Instant.parse(mine.path("createdAt").asString());
    }

    @Test
    void historyIsNewestFirstInPagesOfTwenty() {
        var a = users.create(handle("a"));
        var b = users.create(handle("b"));
        for (int cents = 1; cents <= 25; cents++) {
            api.transfer(a.cookieHeader(), b.handle(), cents).expect(200);
        }

        var first = api.get("/api/transfers", a.cookieHeader()).expect(200).json();
        assertThat(first.path("items").size()).isEqualTo(20);
        String cursor = first.path("nextCursor").asString("");
        assertThat(cursor).as("nextCursor").isNotEmpty();
        var second = api.get("/api/transfers?cursor=" + cursor, a.cookieHeader()).expect(200).json();
        assertThat(second.path("items").size()).isEqualTo(6); // 25 sends and the welcome grant
        assertThat(second.path("nextCursor").isNull() || second.path("nextCursor").isMissingNode())
                .as("nextCursor on the last page")
                .isTrue();

        List<String> amounts = new ArrayList<>();
        first.path("items").forEach(item -> amounts.add(item.path("amount").asString()));
        second.path("items").forEach(item -> amounts.add(item.path("amount").asString()));
        List<String> expected = new ArrayList<>();
        for (int cents = 25; cents >= 1; cents--) {
            expected.add(Integer.toString(cents));
        }
        expected.add("10000");
        assertThat(amounts).containsExactlyElementsOf(expected);
    }

    private static void assertItem(JsonNode item, String direction, String counterparty, String amount, String after) {
        assertThat(item.path("direction").asString()).isEqualTo(direction);
        assertThat(item.path("counterparty").asString()).isEqualTo(counterparty);
        assertThat(item.path("amount").asString()).isEqualTo(amount);
        assertThat(item.path("balanceAfter").asString()).isEqualTo(after);
    }
}
