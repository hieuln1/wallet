// nexxo-fp: 10455333
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The history endpoint and its cursor. */
class HistoryAttackTest extends AttackBase {

    @ParameterizedTest
    @ValueSource(strings = {
        "abc", "-1", "+1", "1.5", "1e3", " 1", "1 ", "１２", "0x10", "1 OR 1=1", "1;DROP TABLE entries", "' OR ''='", "1--",
        "9999999999999999999", "9223372036854775808", "99999999999999999999999999", "%", "null", "undefined", "NaN",
        "1,2", "\u0000"
    })
    void garbageCursorIsRefusedCleanly(String cursor) {
        var alice = user();

        var response = get(alice, "/api/transfers?cursor=" + java.net.URLEncoder.encode(cursor, java.nio.charset.StandardCharsets.UTF_8));

        assertThat(response.status()).as(cursor).isEqualTo(400);
        assertThat(response.errorCode()).isEqualTo("invalid_input");
    }

    @Test
    void fiveThousandDigitCursorIsRefused() {
        assertThat(get(user(), "/api/transfers?cursor=" + "1".repeat(5000)).status()).isEqualTo(400);
    }

    @Test
    void emptyCursorAndRepeatedCursorAreNotServerErrors() {
        var alice = user();
        assertThat(get(alice, "/api/transfers?cursor=").status()).isLessThan(500);
        assertThat(get(alice, "/api/transfers?cursor=5&cursor=6").status()).isLessThan(500);
        assertThat(get(alice, "/api/transfers?cursor=%ff").status()).isLessThan(500);
    }

    @Test
    void cursorZeroAndHugeAreEmptyAndFull() {
        var alice = user();
        assertThat(get(alice, "/api/transfers?cursor=0").body().path("items")).isEmpty();
        assertThat(get(alice, "/api/transfers?cursor=999999999999999999").body().path("items")).hasSize(1);
    }

    @Test
    void pageSizeParametersAreIgnoredAndNeverExceedTwenty() {
        var alice = user();
        var bob = user();
        for (int i = 0; i < 30; i++) {
            send(alice, bob, "1");
        }
        for (String query : new String[] {"limit=100000", "size=100000", "pageSize=999999", "limit=-1", "limit=abc", "count=1000000"}) {
            var response = get(alice, "/api/transfers?" + query);
            assertThat(response.status()).as(query).isEqualTo(200);
            assertThat(response.body().path("items").size()).as(query).isEqualTo(20);
        }
    }

    @Test
    void walkingAllPagesSeesEveryEntryOnceInOrderWithNoGaps() {
        var alice = user();
        var bob = user();
        for (int i = 0; i < 45; i++) {
            send(alice, bob, "1");
            if (i % 5 == 0) {
                send(bob, alice, "1");
            }
        }
        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var response = get(alice, "/api/transfers" + (cursor == null ? "" : "?cursor=" + cursor));
            assertThat(response.status()).isEqualTo(200);
            response.body().path("items").forEach(item -> seen.add(item.path("id").asString() + item.path("direction").asString()));
            cursor = response.body().path("nextCursor").isNull() || response.body().path("nextCursor").isMissingNode()
                    ? null : response.body().path("nextCursor").asString();
            pages++;
        } while (cursor != null && pages < 20);

        assertThat(seen).hasSize((int) entriesOf(alice)).doesNotHaveDuplicates();
        assertThat(entriesOf(alice)).isEqualTo(1 + 45 + 9);
        assertThat(pages).isEqualTo(3);
    }

    @Test
    void exactlyOnePageHasNoNextCursor() {
        var alice = user();
        var bob = user();
        for (int i = 0; i < 19; i++) {
            send(alice, bob, "1"); // welcome + 19 = 20 entries
        }
        var response = get(alice, "/api/transfers");
        assertThat(response.body().path("items")).hasSize(20);
        assertThat(response.body().path("nextCursor").isNull() || response.body().path("nextCursor").isMissingNode()).isTrue();
    }

    @Test
    void anotherUsersEntryIdAsCursorLeaksNothing() {
        var alice = user();
        var bob = user();
        for (int i = 0; i < 5; i++) {
            send(bob, alice, "1");
        }
        long bobsNewest = jdbc.sql("SELECT max(id) FROM entries WHERE account_id = ?").param(account(bob)).query(Long.class).single();

        var response = get(alice, "/api/transfers?cursor=" + (bobsNewest + 2));

        assertThat(response.body().path("items")).hasSize(6); // only Alice's own entries
        response.body().path("items").forEach(item -> {
            assertThat(item.path("counterparty").asString()).isIn(bob.handle(), "Nexxo");
        });
    }

    @Test
    void historyBalancesAreTheRunningBalanceAndAmountsAreDigitStrings() {
        var alice = user();
        var bob = user();
        send(alice, bob, "250");
        send(bob, alice, "40");

        var items = get(alice, "/api/transfers").body().path("items");

        assertThat(items.get(0).path("balanceAfter").asString()).isEqualTo("9790");
        assertThat(items.get(0).path("direction").asString()).isEqualTo("in");
        assertThat(items.get(1).path("balanceAfter").asString()).isEqualTo("9750");
        assertThat(items.get(1).path("amount").asString()).isEqualTo("250");
        assertThat(items.get(2).path("counterparty").asString()).isEqualTo("Nexxo");
    }
}
