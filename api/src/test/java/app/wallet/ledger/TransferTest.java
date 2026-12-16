// nexxo-fp: 6d0b19b4
package app.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class TransferTest extends LedgerTestBase {

    @Test
    void sendMovesMoneyAndWritesTwoEntries() throws Exception {
        var alice = user();
        var bob = user();

        var response = send(alice, key(), body(bob.handle(), "2500"));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().path("balance").asString()).isEqualTo("7500");
        var transfer = response.body().path("transfer");
        assertThat(transfer.path("direction").asString()).isEqualTo("out");
        assertThat(transfer.path("counterparty").asString()).isEqualTo(bob.handle());
        assertThat(transfer.path("amount").asString()).isEqualTo("2500");
        assertThat(transfer.path("note").asString()).isEmpty();
        assertThat(transfer.path("balanceAfter").asString()).isEqualTo("7500");
        assertThat(balance(alice)).isEqualTo(7500);
        assertThat(balance(bob)).isEqualTo(12500);
        assertThat(jdbc.sql("SELECT amount FROM entries WHERE transfer_id = CAST(? AS uuid) ORDER BY amount")
                        .param(transfer.path("id").asString())
                        .query(Long.class)
                        .list())
                .containsExactly(-2500L, 2500L);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_events WHERE user_id = ? AND action = 'transfer'")
                        .param(alice.id())
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void insufficientFundsLeavesNoTrace() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();

        var refused = send(alice, key, body(bob.handle(), "10001"));

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.errorCode()).isEqualTo("insufficient_funds");
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10000);
        assertThat(send(alice, key, body(bob.handle(), "10000")).status()).isEqualTo(200);
        assertThat(balance(alice)).isZero();
    }

    @Test
    void replayReturnsOriginal() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();

        var first = send(alice, key, body(bob.handle(), "100"));
        send(alice, key(), body(bob.handle(), "300"));
        var replay = send(alice, key, body(bob.handle(), "100"));

        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(replay.body().path("balance").asString()).isEqualTo("9900");
        assertThat(transfersSentBy(alice)).isEqualTo(2);
        assertThat(balance(alice)).isEqualTo(9600);
    }

    @Test
    void replayWithDifferentBody() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();
        send(alice, key, body(bob.handle(), "100"));

        var withNote = body(bob.handle(), "100");
        withNote.put("note", "lunch");

        for (Map<String, Object> changed : java.util.List.of(body(bob.handle(), "101"), body(user().handle(), "100"), withNote)) {
            var response = send(alice, key, changed);
            assertThat(response.status()).isEqualTo(422);
            assertThat(response.errorCode()).isEqualTo("idempotency_mismatch");
        }
        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertThat(balance(alice)).isEqualTo(9900);
    }

    @Test
    void rejectsSelfZeroAndOverLimit() throws Exception {
        var alice = user();
        var bob = user();

        rejected(alice, key(), body(alice.handle(), "100"));
        rejected(alice, key(), body(" " + alice.handle().toUpperCase() + " ", "100"));
        for (String amount : new String[] {"0", "1000001", "1.5", "-5", "1e3", "007", " 5", "99999999999999999999", ""}) {
            rejected(alice, key(), body(bob.handle(), amount));
        }
        rejected(alice, key(), body(bob.handle(), null));
        Map<String, Object> number = body(bob.handle(), null);
        number.put("amount", 100);
        rejected(alice, key(), number);
        rejected(alice, key(), body(null, "100"));
        rejected(alice, key(), body("no spaces", "100"));
        var longNote = body(bob.handle(), "100");
        longNote.put("note", "x".repeat(141));
        rejected(alice, key(), longNote);
        var nulNote = body(bob.handle(), "100");
        nulNote.put("note", "a\u0000b");
        rejected(alice, key(), nulNote);
        rejected(alice, null, body(bob.handle(), "100"));
        rejected(alice, "not-a-uuid", body(bob.handle(), "100"));
        rejected(alice, "welcome:" + alice.id(), body(bob.handle(), "100"));

        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10000);
    }

    private void rejected(app.wallet.support.TestUsers.TestUser from, String key, Map<String, Object> body) throws Exception {
        var response = send(from, key, body);
        assertThat(response.status()).as("%s %s", key, body).isEqualTo(400);
        assertThat(response.errorCode()).isEqualTo("invalid_input");
    }

    @Test
    void noteOfExactly140CharactersIsKept() throws Exception {
        var alice = user();
        var body = body(user().handle(), "1");
        String note = "💸".repeat(140);
        body.put("note", note);

        var response = send(alice, key(), body);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().path("transfer").path("note").asString()).isEqualTo(note);
    }

    @Test
    void unknownRecipientIsNotFound() throws Exception {
        var alice = user();

        var response = send(alice, key(), body("nobody_here_at_all", "100"));

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.errorCode()).isEqualTo("recipient_not_found");
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void recipientIsNormalised() throws Exception {
        var alice = user();
        var bob = user();
        String typed = "  " + bob.handle().toUpperCase() + " ";

        var found = call(alice, "/api/recipients/{handle}", typed);
        var sent = send(alice, key(), body(typed, "100"));

        assertThat(found.status()).isEqualTo(200);
        assertThat(found.body().path("handle").asString()).isEqualTo(bob.handle());
        assertThat(sent.body().path("transfer").path("counterparty").asString()).isEqualTo(bob.handle());
        assertThat(balance(bob)).isEqualTo(10100);
    }
}
