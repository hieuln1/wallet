// nexxo-fp: d0b037e1
package app.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.wallet.support.TestUsers;
import app.wallet.support.WalletTest;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@WalletTest
class MigrationTest {
    private static final UUID SYSTEM = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired TestUsers users;

    /**
     * One transfer of 100 from a new user to another with the given two entry amounts. The balances are
     * written to match the entries, so only the entry amounts can make the ledger rules fail.
     */
    private UUID transfer(long debit, long credit) {
        var from = users.create("m" + UUID.randomUUID().toString().substring(0, 8));
        var to = users.create("m" + UUID.randomUUID().toString().substring(0, 8));
        UUID fromAccount = jdbc.sql("SELECT id FROM accounts WHERE user_id = ?").param(from.id()).query(UUID.class).single();
        UUID toAccount = jdbc.sql("SELECT id FROM accounts WHERE user_id = ?").param(to.id()).query(UUID.class).single();
        UUID transfer = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account, amount) "
                            + "VALUES (?, 'transfer', ?, ?, 'h', ?, ?, 100)")
                    .params(transfer, from.id(), transfer.toString(), fromAccount, toAccount)
                    .update();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, ?)")
                    .params(transfer, fromAccount, debit, 10_000 + debit)
                    .update();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, ?)")
                    .params(transfer, toAccount, credit, 10_000 + credit)
                    .update();
            jdbc.sql("UPDATE accounts SET balance = ? WHERE id = ?").params(10_000 + debit, fromAccount).update();
            jdbc.sql("UPDATE accounts SET balance = ? WHERE id = ?").params(10_000 + credit, toAccount).update();
        });
        return transfer;
    }

    @Test
    void balancedTransferCommits() {
        UUID id = transfer(-100, 100);
        assertThat(jdbc.sql("SELECT count(*) FROM entries WHERE transfer_id = ?").param(id).query(Long.class).single())
                .isEqualTo(2L);
    }

    @Test
    void unbalancedTransferFailsAtCommit() {
        assertThatThrownBy(() -> transfer(-100, 99)).hasStackTraceContaining("do not sum to zero");
    }

    @Test
    void ledgerRowsCannotBeChanged() {
        UUID id = transfer(-100, 100);
        assertThatThrownBy(() -> jdbc.sql("UPDATE entries SET amount = 1 WHERE transfer_id = ?").param(id).update())
                .hasStackTraceContaining("append only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM transfers WHERE id = ?").param(id).update())
                .hasStackTraceContaining("append only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE audit_events").update()).hasStackTraceContaining("append only");
    }

    @Test
    void userAccountCannotGoNegative() {
        var user = users.create("n" + UUID.randomUUID().toString().substring(0, 8));
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO accounts (id, user_id, balance) VALUES (?, ?, -1)")
                        .params(UUID.randomUUID(), user.id())
                        .update())
                .hasStackTraceContaining("accounts_balance_not_negative");
    }
}
