// nexxo-fp: 56ab29d1
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;

/**
 * Attacks straight at the database, as someone who found a way to run SQL as the application. Every statement runs
 * in a transaction that is rolled back, so nothing here is ever committed (the immutable tables could not be
 * cleaned up). SET CONSTRAINTS ALL IMMEDIATE makes the deferred sum-to-zero trigger fire before the rollback.
 */
class DatabaseAttackTest extends AttackBase {

    /** True if the database accepted every statement, including the deferred checks. */
    private boolean accepted(Consumer<org.springframework.jdbc.core.simple.JdbcClient> work) {
        var accepted = new AtomicBoolean(false);
        try {
            tx.executeWithoutResult(status -> {
                status.setRollbackOnly();
                try {
                    work.accept(jdbc);
                    jdbc.sql("SET CONSTRAINTS ALL IMMEDIATE").update();
                    accepted.set(true);
                } catch (DataAccessException refused) {
                    // expected for the attacks that hold
                }
            });
        } catch (org.springframework.transaction.TransactionSystemException brokenConnection) {
            // Postgres refused with SQLSTATE 0A000 and the pool then discarded the connection: still a refusal.
        }
        return accepted.get();
    }

    private UUID newTransfer(org.springframework.jdbc.core.simple.JdbcClient db, UUID initiator, UUID from, UUID to, long amount) {
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account, amount)"
                        + " VALUES (?, 'transfer', ?, ?, 'x', ?, ?, ?)")
                .params(id, initiator, UUID.randomUUID().toString(), from, to, amount)
                .update();
        return id;
    }

    private void entry(org.springframework.jdbc.core.simple.JdbcClient db, UUID transfer, UUID account, long amount, long after) {
        db.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, ?)")
                .params(transfer, account, amount, after)
                .update();
    }

    // ---- attacks that held -------------------------------------------------------------------------------

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE entries SET amount = amount",
        "UPDATE entries SET amount = 1 WHERE id = (SELECT min(id) FROM entries)",
        "UPDATE entries SET account_id = account_id",
        "DELETE FROM entries",
        "DELETE FROM entries WHERE id = (SELECT min(id) FROM entries)",
        "UPDATE transfers SET amount = amount",
        "UPDATE transfers SET note = 'x'",
        "DELETE FROM transfers",
        "UPDATE audit_events SET action = 'x'",
        "DELETE FROM audit_events",
        "TRUNCATE entries",
        "TRUNCATE transfers",
        "TRUNCATE transfers CASCADE",
        "TRUNCATE audit_events",
        "TRUNCATE entries, transfers, audit_events",
        "TRUNCATE accounts CASCADE",
        "TRUNCATE users CASCADE",
        "DELETE FROM accounts",
        "DELETE FROM users"
    })
    void historyCannotBeRewrittenOrWipedWithPlainSql(String sql) {
        user(); // make sure every table has rows
        assertThat(accepted(db -> db.sql(sql).update())).as(sql).isFalse();
    }

    @Test
    void entriesThatDoNotSumToZeroAreRefused() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 9_900);
        })).as("one entry only").isFalse();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 9_900);
            entry(db, t, account(bob), 99, 10_099);
        })).as("99 against 100").isFalse();
    }

    @Test
    void aTransferToTheSameAccountIsRefused() {
        var alice = user();
        assertThat(accepted(db -> newTransfer(db, alice.id(), account(alice), account(alice), 100))).isFalse();
    }

    @Test
    void zeroAndNegativeTransferAmountsAreRefused() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> newTransfer(db, alice.id(), account(alice), account(bob), 0))).isFalse();
        assertThat(accepted(db -> newTransfer(db, alice.id(), account(alice), account(bob), -5))).isFalse();
    }

    @Test
    void aUserAccountCannotBeDrivenNegative() {
        var alice = user();
        assertThat(accepted(db -> db.sql("UPDATE accounts SET balance = -1 WHERE id = ?").param(account(alice)).update()))
                .isFalse();
    }

    @Test
    void theSystemAccountMayGoNegative() {
        assertThat(accepted(db -> db.sql("UPDATE accounts SET balance = -1 WHERE id = ?").param(SYSTEM).update())).isTrue();
    }

    @Test
    void theSameIdempotencyKeyTwiceForOneInitiatorIsRefused() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> {
            UUID first = newTransfer(db, alice.id(), account(alice), account(bob), 1);
            String key = db.sql("SELECT idempotency_key FROM transfers WHERE id = ?").param(first).query(String.class).single();
            db.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account,"
                            + " amount) VALUES (?, 'transfer', ?, ?, 'x', ?, ?, 1)")
                    .params(UUID.randomUUID(), alice.id(), key, account(alice), account(bob))
                    .update();
        })).isFalse();
    }

    @Test
    void anOverlongNoteIsRefusedByTheDatabaseToo() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> db.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash,"
                                + " from_account, to_account, amount, note) VALUES (?, 'transfer', ?, ?, 'x', ?, ?, 1, ?)")
                        .params(UUID.randomUUID(), alice.id(), key(), account(alice), account(bob), "a".repeat(141))
                        .update()))
                .isFalse();
    }

    @Test
    void reconcileNoticesATamperedBalance() {
        var alice = user();
        var drifted = new AtomicBoolean(false);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.sql("UPDATE accounts SET balance = balance + 1 WHERE id = ?").param(account(alice)).update();
            drifted.set(!jdbc.sql("""
                            SELECT a.id FROM accounts a LEFT JOIN entries e ON e.account_id = a.id
                            GROUP BY a.id HAVING a.balance <> COALESCE(sum(e.amount), 0)""")
                    .query(UUID.class)
                    .list()
                    .isEmpty());
        });
        assertThat(drifted).isTrue();
    }

    // ---- attacks that broke something --------------------------------------------------------------------

    /** BUG: the sum-to-zero trigger only looks at the sum, not at which accounts or how much the transfer says. */
    @Test
    void entriesForAccountsOutsideTheTransferAreRefused() {
        var alice = user();
        var bob = user();
        var carol = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 9_900);
            entry(db, t, account(carol), 100, 10_100); // the transfer says Bob
        })).isFalse();
    }

    /** BUG: same cause; entries of 5000 are accepted for a transfer row of 100. */
    @Test
    void entriesWithADifferentAmountThanTheirTransferAreRefused() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -5_000, 5_000);
            entry(db, t, account(bob), 5_000, 15_000);
        })).isFalse();
    }

    /** BUG: balance_after is free text as far as the database is concerned. */
    @Test
    void entryWithAWrongBalanceAfterIsRefused() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 123_456_789);
            entry(db, t, account(bob), 100, -42);
        })).isFalse();
    }

    /** BUG: an entry may be written for an account without touching accounts.balance; only reconcile notices. */
    @Test
    void anEntryThatDoesNotUpdateTheCachedBalanceIsRefusedAtCommit() {
        var alice = user();
        var bob = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, alice.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 9_900);
            entry(db, t, account(bob), 100, 10_100);
            // accounts.balance is left alone: the ledger and the cache now disagree
        })).isFalse();
    }

    /** BUG: the deferred trigger fires on entry inserts only, so a transfer with no entries commits. */
    @Test
    void aTransferWithNoEntriesCannotCommit() {
        var alice = user();
        var bob = user();
        // This one is really committed (transfers cannot be deleted), once, with its own users.
        boolean committed = true;
        try {
            tx.executeWithoutResult(status -> newTransfer(jdbc, alice.id(), account(alice), account(bob), 100));
        } catch (DataAccessException | org.springframework.transaction.TransactionSystemException refused) {
            committed = false;
        }
        assertThat(committed).as("a transfer row with no money movement was committed").isFalse();
    }

    /** BUG: "only the system account may go negative" is not in the schema: any account with a NULL user may. */
    @Test
    void aSecondOverdraftableAccountCannotBeCreated() {
        assertThat(accepted(db -> db.sql("INSERT INTO accounts (id, user_id, balance) VALUES (?, NULL, -1000000)")
                        .param(UUID.randomUUID())
                        .update()))
                .isFalse();
    }

    /** BUG: accounts are not protected, so a user account can be turned into an overdraftable one. */
    @Test
    void aUserAccountCannotBeDetachedFromItsUser() {
        var alice = user();
        UUID id = account(alice);
        assertThat(accepted(db -> {
            db.sql("UPDATE accounts SET user_id = NULL WHERE id = ?").param(id).update();
            db.sql("UPDATE accounts SET balance = -999999 WHERE id = ?").param(id).update();
        })).isFalse();
    }

    /** BUG: the initiator need not own the source account, so the audit trail can blame the wrong user. */
    @Test
    void aTransferCannotBeInitiatedByNeitherOfItsParties() {
        var alice = user();
        var bob = user();
        var mallory = user();
        assertThat(accepted(db -> {
            UUID t = newTransfer(db, mallory.id(), account(alice), account(bob), 100);
            entry(db, t, account(alice), -100, 9_900);
            entry(db, t, account(bob), 100, 10_100);
            db.sql("UPDATE accounts SET balance = 9900 WHERE id = ?").param(account(alice)).update();
            db.sql("UPDATE accounts SET balance = 10100 WHERE id = ?").param(account(bob)).update();
        })).isFalse();
    }

    /** BUG: a second welcome grant for one user needs only a different key. */
    @Test
    void aSecondWelcomeGrantForTheSameUserIsRefused() {
        var alice = user();
        assertThat(accepted(db -> {
            UUID t = UUID.randomUUID();
            db.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account,"
                            + " amount) VALUES (?, 'welcome', ?, ?, 'x', ?, ?, 10000)")
                    .params(t, alice.id(), "welcome-again", SYSTEM, account(alice))
                    .update();
            long system = db.sql("UPDATE accounts SET balance = balance - 10000 WHERE id = ? RETURNING balance").param(SYSTEM)
                    .query(Long.class).single();
            entry(db, t, SYSTEM, -10_000, system);
            db.sql("UPDATE accounts SET balance = balance + 10000 WHERE id = ?").param(account(alice)).update();
            entry(db, t, account(alice), 10_000, 20_000);
        })).isFalse();
    }

    @Test
    void ledgerStaysConsistentAfterEverythingAbove() {
        assertLedgerConsistent();
    }
}
