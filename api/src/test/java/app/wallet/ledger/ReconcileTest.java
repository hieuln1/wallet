// nexxo-fp: 5d057bed
package app.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class ReconcileTest extends LedgerTestBase {

    record Run(int exitCode, String output) {}

    @Autowired DataSource dataSource;

    private Run reconcile() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var connection = dataSource.getConnection()) {
            int exitCode = Reconcile.run(connection, new PrintStream(out, true));
            return new Run(exitCode, out.toString());
        }
    }

    @Test
    void reconcileDetectsDrift() throws Exception {
        var alice = user();
        var bob = user();
        send(alice, key(), body(bob.handle(), "100"));
        String account = jdbc.sql("SELECT id::text FROM accounts WHERE user_id = ?")
                .param(alice.id())
                .query(String.class)
                .single();

        // Other tests share this database, so only look for this test's account.
        assertThat(reconcile().output()).doesNotContain(account);

        jdbc.sql("UPDATE accounts SET balance = balance + 1 WHERE user_id = ?").param(alice.id()).update();
        try {
            var drifted = reconcile();
            assertThat(drifted.exitCode()).isEqualTo(1);
            assertThat(drifted.output()).contains("account " + account + ": balance 9901, entries 9900");
        } finally {
            jdbc.sql("UPDATE accounts SET balance = balance - 1 WHERE user_id = ?").param(alice.id()).update();
        }
    }
}
