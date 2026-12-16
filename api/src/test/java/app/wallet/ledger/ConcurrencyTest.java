// nexxo-fp: 3d662287
package app.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class ConcurrencyTest extends LedgerTestBase {

    private static <T> List<T> inParallel(List<Callable<T>> tasks) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<T> results = new ArrayList<>();
            for (var future : executor.invokeAll(tasks)) {
                results.add(future.get());
            }
            return results;
        }
    }

    @Test
    void parallelSendsNeverOverdraw() throws Exception {
        var alice = user();
        var bob = user();
        List<Callable<Integer>> sends = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            sends.add(() -> send(alice, key(), body(bob.handle(), "1000")).status());
        }

        var statuses = inParallel(sends);

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(10);
        assertThat(statuses).filteredOn(status -> status == 422).hasSize(30);
        assertThat(balance(alice)).isZero();
        assertThat(balance(bob)).isEqualTo(20000);
    }

    @Test
    void opposingSendsDoNotDeadlock() throws Exception {
        var alice = user();
        var bob = user();
        List<Callable<Integer>> sends = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            sends.add(() -> send(alice, key(), body(bob.handle(), "10")).status());
            sends.add(() -> send(bob, key(), body(alice.handle(), "10")).status());
        }

        assertThat(inParallel(sends)).containsOnly(200);
        assertThat(balance(alice)).isEqualTo(10000);
        assertThat(balance(bob)).isEqualTo(10000);
    }

    @Test
    void sameKeyInParallelMovesMoneyOnce() throws Exception {
        var alice = user();
        var bob = user();
        String key = key();
        List<Callable<Response>> sends = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            sends.add(() -> send(alice, key, body(bob.handle(), "100")));
        }

        var responses = inParallel(sends);

        assertThat(responses).containsOnly(responses.getFirst());
        assertThat(responses.getFirst().status()).isEqualTo(200);
        assertThat(transfersSentBy(alice)).isEqualTo(1);
        assertThat(balance(alice)).isEqualTo(9900);
    }
}
