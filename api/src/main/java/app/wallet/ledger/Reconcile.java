// nexxo-fp: 984f50d7
package app.wallet.ledger;

import java.io.PrintStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * `gradlew reconcile`: checks that every cached balance equals the sum of the account's entries.
 * Exits 1 and prints each account that differs. Plain JDBC, so it does not start the application.
 */
public final class Reconcile {
    // One statement, so it sees one snapshot even while transfers are running.
    private static final String DRIFTED = """
            SELECT a.id, a.balance, COALESCE(sum(e.amount), 0) AS total
            FROM accounts a LEFT JOIN entries e ON e.account_id = a.id
            GROUP BY a.id
            HAVING a.balance <> COALESCE(sum(e.amount), 0)
            ORDER BY a.id
            """;

    private Reconcile() {}

    public static void main(String[] args) throws SQLException {
        try (var connection = DriverManager.getConnection(
                env("SPRING_DATASOURCE_URL", "jdbc:postgresql://localhost:5432/wallet"),
                env("SPRING_DATASOURCE_USERNAME", "wallet"),
                env("SPRING_DATASOURCE_PASSWORD", "wallet"))) {
            System.exit(run(connection, System.out));
        }
    }

    static int run(Connection connection, PrintStream out) throws SQLException {
        int drifted = 0;
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery(DRIFTED)) {
            while (rows.next()) {
                drifted++;
                out.println("account " + rows.getString("id") + ": balance " + rows.getString("balance")
                        + ", entries " + rows.getString("total"));
            }
        }
        out.println(drifted == 0 ? "All balances match their entries" : drifted + " account(s) do not match");
        return drifted == 0 ? 0 : 1;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
