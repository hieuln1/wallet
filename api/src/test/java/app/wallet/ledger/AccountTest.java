// nexxo-fp: abe5fec9
package app.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.wallet.common.WelcomeGrant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import tools.jackson.databind.JsonNode;

/** Welcome grant, /api/me, recipients and history. */
class AccountTest extends LedgerTestBase {

    @Autowired WelcomeGrant welcome;

    @Test
    void welcomeGrantIsAnOrdinaryTransferFromTheSystemAccount() throws Exception {
        var alice = user();

        var me = call(alice, "/api/me");
        var history = call(alice, "/api/transfers");

        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().path("handle").asString()).isEqualTo(alice.handle());
        assertThat(me.body().path("balance").asString()).isEqualTo("10000");
        assertThat(history.body().path("items")).hasSize(1);
        JsonNode grant = history.body().path("items").get(0);
        assertThat(grant.path("direction").asString()).isEqualTo("in");
        assertThat(grant.path("counterparty").asString()).isEqualTo("Nexxo");
        assertThat(grant.path("amount").asString()).isEqualTo("10000");
        assertThat(grant.path("balanceAfter").asString()).isEqualTo("10000");
        assertThat(grant.path("createdAt").asString()).endsWith("Z");
        assertThat(history.body().path("nextCursor").isNull()).isTrue();
        assertThat(jdbc.sql("SELECT kind || ' ' || idempotency_key || ' ' || from_account FROM transfers WHERE initiator_id = ?")
                        .param(alice.id())
                        .query(String.class)
                        .single())
                .isEqualTo("welcome welcome:" + alice.id() + " " + SYSTEM);
    }

    @Test
    void welcomeGrantNeedsTheCallersTransaction() {
        assertThatThrownBy(() -> welcome.grantWelcome(UUID.randomUUID()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void unknownRecipientHandleIsNotFound() throws Exception {
        var alice = user();

        for (String handle : new String[] {"nobody_here_at_all", "Nexxo!", "x"}) {
            var response = call(alice, "/api/recipients/{handle}", handle);
            assertThat(response.status()).as(handle).isEqualTo(404);
            assertThat(response.errorCode()).isEqualTo("recipient_not_found");
        }
    }

    @Test
    void historyIsNewestFirstInPagesOfTwenty() throws Exception {
        var alice = user();
        var bob = user();
        for (int cents = 1; cents <= 24; cents++) {
            assertThat(send(alice, key(), body(bob.handle(), Integer.toString(cents))).status()).isEqualTo(200);
        }

        var first = call(bob, "/api/transfers");
        var second = call(bob, "/api/transfers?cursor={cursor}", first.body().path("nextCursor").asString());

        assertThat(first.body().path("items")).hasSize(20);
        assertThat(second.body().path("items")).hasSize(5);
        assertThat(second.body().path("nextCursor").isNull()).isTrue();
        List<String> amounts = new ArrayList<>();
        first.body().path("items").forEach(item -> amounts.add(item.path("amount").asString()));
        second.body().path("items").forEach(item -> amounts.add(item.path("amount").asString()));
        assertThat(amounts).startsWith("24", "23").endsWith("2", "1", "10000").hasSize(25);
        assertThat(first.body().path("items").get(0).path("direction").asString()).isEqualTo("in");
        assertThat(first.body().path("items").get(0).path("counterparty").asString()).isEqualTo(alice.handle());
        assertThat(first.body().path("items").get(0).path("balanceAfter").asString()).isEqualTo("10300");
    }

    @Test
    void badCursorIsInvalidInput() throws Exception {
        var alice = user();

        for (String cursor : new String[] {"abc", "-1", "99999999999999999999"}) {
            var response = call(alice, "/api/transfers?cursor={cursor}", cursor);
            assertThat(response.status()).as(cursor).isEqualTo(400);
            assertThat(response.errorCode()).isEqualTo("invalid_input");
        }
    }
}
