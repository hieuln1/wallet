// nexxo-fp: 44d0d671
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Attacks on replay and idempotency. Every test here is a regression test unless its name says otherwise. */
class IdempotencyAttackTest extends AttackBase {

    @Test
    void sameKeyWithAnyDifferentFieldIsMismatchAndMovesNothing() {
        var alice = user();
        var bob = user();
        var carol = user();
        String key = key();
        assertThat(send(alice, key, body(bob.handle(), "100")).status()).isEqualTo(200);

        assertThat(send(alice, key, body(bob.handle(), "101")).errorCode()).isEqualTo("idempotency_mismatch");
        assertThat(send(alice, key, body(carol.handle(), "100")).errorCode()).isEqualTo("idempotency_mismatch");
        var withNote = body(bob.handle(), "100");
        withNote.put("note", "x");
        assertThat(send(alice, key, withNote).errorCode()).isEqualTo("idempotency_mismatch");

        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertThat(balance(alice)).isEqualTo(10_000 - 100);
        assertThat(balance(bob)).isEqualTo(10_000 + 100);
        assertThat(balance(carol)).isEqualTo(10_000);
        assertLedgerConsistent();
    }

    @Test
    void sameKeyFromTwoUsersAreIndependentTransfers() {
        var alice = user();
        var bob = user();
        var carol = user();
        String key = key();

        var first = send(alice, key, body(carol.handle(), "300"));
        var second = send(bob, key, body(carol.handle(), "300"));

        assertThat(first.status()).isEqualTo(200);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body().path("transfer").path("id").asString())
                .isNotEqualTo(first.body().path("transfer").path("id").asString());
        assertThat(balance(carol)).isEqualTo(10_600);
        // Bob replaying must see his own transfer, never Alice's.
        var replay = send(bob, key, body(carol.handle(), "300"));
        assertThat(replay.body().path("transfer").path("id").asString())
                .isEqualTo(second.body().path("transfer").path("id").asString());
        assertThat(balance(carol)).isEqualTo(10_600);
    }

    @Test
    void failedTransferDoesNotUseUpItsKey() {
        var alice = user();
        var bob = user();
        String key = key();
        assertThat(send(alice, key, body(bob.handle(), "10001")).errorCode()).isEqualTo("insufficient_funds");
        assertThat(transfersSentBy(alice)).isZero();

        // The same key may now carry a different body, because the failed one left no trace.
        assertThat(send(alice, key, body(bob.handle(), "5")).status()).isEqualTo(200);
        assertThat(balance(alice)).isEqualTo(9_995);
        // And now the key is used: a different body is a mismatch.
        assertThat(send(alice, key, body(bob.handle(), "10001")).errorCode()).isEqualTo("idempotency_mismatch");
        assertLedgerConsistent();
    }

    @Test
    void retryOfFailedTransferSucceedsOnceFunded() {
        var alice = user();
        var bob = user();
        String key = key();
        assertThat(send(alice, key, body(bob.handle(), "15000")).errorCode()).isEqualTo("insufficient_funds");
        fund(alice, 5_000);
        assertThat(send(alice, key, body(bob.handle(), "15000")).status()).isEqualTo(200);
        assertThat(send(alice, key, body(bob.handle(), "15000")).status()).isEqualTo(200);
        assertThat(balance(alice)).isZero();
        assertThat(balance(bob)).isEqualTo(25_000);
        assertLedgerConsistent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "abc", "not-a-uuid", "00000000000000000000000000000000",
        "{11111111-2222-3333-4444-555555555555}", " 11111111-2222-3333-4444-555555555555",
        "11111111-2222-3333-4444-555555555555 ", "11111111-2222-3333-4444-5555555555555",
        "11111111-2222-3333-4444-55555555555", "welcome:11111111-2222-3333-4444-555555555555",
        "11111111-2222-3333-4444-55555555555g", "１１１１１１１１-2222-3333-4444-555555555555",
        "11111111-2222-3333-4444-555555555555,11111111-2222-3333-4444-555555555555"
    })
    void malformedKeysAreRefusedBeforeAnythingMoves(String badKey) {
        var alice = user();
        var bob = user();

        var response = send(alice, badKey, body(bob.handle(), "10"));

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.errorCode()).isEqualTo("invalid_input");
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10_000);
    }

    @Test
    void fiveThousandCharacterKeyIsRefused() {
        var alice = user();
        var bob = user();
        assertThat(send(alice, "1".repeat(5000), body(bob.handle(), "10")).status()).isEqualTo(400);
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void missingKeyIsRefused() {
        var alice = user();
        var bob = user();
        var response = send(alice, null, body(bob.handle(), "10"));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.errorCode()).isEqualTo("invalid_input");
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void upperAndLowerCaseOfTheSameUuidAreOneKey() {
        var alice = user();
        var bob = user();
        String lower = key();

        var first = send(alice, lower, body(bob.handle(), "10"));
        var second = send(alice, lower.toUpperCase(), body(bob.handle(), "10"));

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body().path("transfer").path("id").asString())
                .isEqualTo(first.body().path("transfer").path("id").asString());
        assertThat(transfersSentBy(alice)).isEqualTo(1);
    }

    @Test
    void replayWithEquivalentRecipientSpellingAndNullNoteIsTheSameRequest() {
        var alice = user();
        var bob = user();
        String key = key();
        var plain = body(bob.handle(), "10");
        var first = send(alice, key, plain);
        var spelled = body("  " + bob.handle().toUpperCase() + " ", "10");
        spelled.put("note", "");

        var second = send(alice, key, spelled);

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body().path("transfer").path("id").asString())
                .isEqualTo(first.body().path("transfer").path("id").asString());
        assertThat(transfersSentBy(alice)).isEqualTo(1);
    }

    @Test
    void replayAfterBalanceChangedReturnsTheOriginalResponseUnchanged() {
        var alice = user();
        var bob = user();
        String key = key();
        var first = send(alice, key, body(bob.handle(), "1000"));
        send(alice, key(), body(bob.handle(), "2000"));

        var replay = send(alice, key, body(bob.handle(), "1000"));

        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(replay.body().path("balance").asString()).isEqualTo("9000");
    }

    @Test
    void fiftyParallelIdenticalRequestsMoveMoneyOnceAndAnswerAlike() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();
        List<Callable<Response>> calls = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            calls.add(() -> send(alice, key, body(bob.handle(), "700")));
        }

        var responses = inParallel(calls);

        assertThat(responses).extracting(Response::status).containsOnly(200);
        assertThat(responses).extracting(Response::body).containsOnly(responses.getFirst().body());
        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertThat(entriesOf(alice)).isEqualTo(2); // welcome + one send
        assertThat(auditTransfers(alice)).isEqualTo(1);
        assertThat(balance(alice)).isEqualTo(9_300);
        assertThat(balance(bob)).isEqualTo(10_700);
        assertLedgerConsistent();
    }

    @Test
    void sameKeyWithTwoDifferentBodiesInParallelOnlyOneWins() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();
        List<Callable<Response>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String amount = i % 2 == 0 ? "100" : "200";
            calls.add(() -> send(alice, key, body(bob.handle(), amount)));
        }

        var responses = inParallel(calls);

        assertThat(responses).filteredOn(r -> r.status() == 200).isNotEmpty();
        assertThat(responses).filteredOn(r -> r.status() != 200).extracting(Response::errorCode)
                .containsOnly("idempotency_mismatch");
        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertLedgerConsistent();
    }

    @Test
    void retryWhileTheFirstRequestIsStillRunningDoesNotPayTwice() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // Another transaction holds Alice's account row, so the first send stalls mid-transaction.
            var holder = executor.submit(() -> tx.executeWithoutResult(status -> {
                jdbc.sql("SELECT balance FROM accounts WHERE id = ? FOR UPDATE").param(account(alice)).query().listOfRows();
                locked.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var first = executor.submit(() -> send(alice, key, body(bob.handle(), "400")));
            Thread.sleep(700);
            var retry = executor.submit(() -> send(alice, key, body(bob.handle(), "400")));
            Thread.sleep(700);
            assertThat(first.isDone()).as("first request is still running").isFalse();
            assertThat(retry.isDone()).as("retry waits for the first").isFalse();

            release.countDown();
            holder.get();

            assertThat(first.get().status()).isEqualTo(200);
            assertThat(retry.get().status()).isEqualTo(200);
            assertThat(retry.get().body()).isEqualTo(first.get().body());
        }
        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertThat(balance(alice)).isEqualTo(9_600);
        assertLedgerConsistent();
    }

    @Test
    void parallelRetriesOfAFailingTransferAllFailCleanly() throws Exception {
        // Retries wait on the unique key of a request that then rolls back; each must fail cleanly on its own.
        var alice = user();
        var bob = user();
        String key = key();
        List<Callable<Response>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            calls.add(() -> send(alice, key, body(bob.handle(), "10001")));
        }
        var responses = inParallel(calls);
        assertThat(responses).extracting(Response::errorCode).containsOnly("insufficient_funds");
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(UUID.fromString(key)).isNotNull();
        assertLedgerConsistent();
    }
}
