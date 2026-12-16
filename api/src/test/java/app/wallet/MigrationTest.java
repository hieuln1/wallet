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

    /** One transfer from the system account with the given two entry amounts. */
    private UUID transfer(long debit, long credit) {
        var user = users.create("m" + UUID.randomUUID().toString().substring(0, 8));
        UUID account = UUID.randomUUID();
        UUID transfer = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            jdbc.sql("INSERT INTO accounts (id, user_id, balance) VALUES (?, ?, 0)").params(account, user.id()).update();
            jdbc.sql("INSERT INTO transfers (id, kind, initiator_id, idempotency_key, request_hash, from_account, to_account, amount) "
                            + "VALUES (?, 'welcome', ?, ?, 'h', ?, ?, 100)")
                    .params(transfer, user.id(), transfer.toString(), SYSTEM, account)
                    .update();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, 0)")
                    .params(transfer, SYSTEM, debit)
                    .update();
            jdbc.sql("INSERT INTO entries (transfer_id, account_id, amount, balance_after) VALUES (?, ?, ?, 0)")
                    .params(transfer, account, credit)
                    .update();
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
