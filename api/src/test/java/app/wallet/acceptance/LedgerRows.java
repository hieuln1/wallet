// nexxo-fp: 94e9ff5a
package app.wallet.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Reads the ledger tables of V1__init.sql directly, limited to the given users. */
final class LedgerRows {
    private final JdbcClient jdbc;

    LedgerRows(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Transfers the user started, not counting the welcome grant. */
    long transfersSentBy(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM transfers WHERE initiator_id = ? AND kind = 'transfer'")
                .param(userId)
                .query(Long.class)
                .single();
    }

    /**
     * For each user: the cached balance equals the sum of the entries, every balance_after equals the running sum, and
     * every transfer touching the account has exactly two entries of +amount and -amount.
     */
    void assertConsistent(List<UUID> userIds) {
        for (UUID userId : userIds) {
            UUID account = jdbc.sql("SELECT id FROM accounts WHERE user_id = ?").param(userId).query(UUID.class).single();
            long balance = jdbc.sql("SELECT balance FROM accounts WHERE id = ?").param(account).query(Long.class).single();
            long sum = jdbc.sql("SELECT coalesce(sum(amount), 0) FROM entries WHERE account_id = ?")
                    .param(account)
                    .query(Long.class)
                    .single();
            assertThat(balance).as("cached balance of user %s", userId).isEqualTo(sum).isNotNegative();

            long wrongRunning = jdbc.sql("SELECT count(*) FROM (SELECT balance_after, sum(amount) OVER (ORDER BY id) AS running "
                            + "FROM entries WHERE account_id = ?) e WHERE balance_after <> running")
                    .param(account)
                    .query(Long.class)
                    .single();
            assertThat(wrongRunning).as("entries with a wrong balance_after, user %s", userId).isZero();

            long badTransfers = jdbc.sql("SELECT count(*) FROM transfers t WHERE (t.from_account = ? OR t.to_account = ?) AND ("
                            + "(SELECT count(*) FROM entries e WHERE e.transfer_id = t.id) <> 2 "
                            + "OR NOT EXISTS (SELECT 1 FROM entries e WHERE e.transfer_id = t.id AND e.account_id = t.from_account AND e.amount = -t.amount) "
                            + "OR NOT EXISTS (SELECT 1 FROM entries e WHERE e.transfer_id = t.id AND e.account_id = t.to_account AND e.amount = t.amount))")
                    .params(account, account)
                    .query(Long.class)
                    .single();
            assertThat(badTransfers).as("transfers without matching entries, user %s", userId).isZero();
        }
    }
}
