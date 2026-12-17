// nexxo-fp: 6a1ebe5c
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import app.wallet.support.TestUsers.TestUser;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;

/** Parallel attacks: lost updates, deadlocks, overdraft, drift between balance and entries. All regression. */
class ConcurrencyAttackTest extends AttackBase {

    @Test
    void burstFromOneAccountToManyRecipientsNeverOverdrawsAndBalancesMatchEntries() throws Exception {
        var alice = user();
        List<TestUser> bobs = List.of(user(), user(), user(), user());
        record Sent(int to, long amount, int status) {}
        List<Callable<Sent>> sends = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            int to = i % bobs.size();
            long amount = 100 + ThreadLocalRandom.current().nextInt(300);
            sends.add(() -> new Sent(to, amount, send(alice, key(), body(bobs.get(to).handle(), Long.toString(amount))).status()));
        }

        var results = inParallel(sends);

        assertThat(results).extracting(Sent::status).containsOnly(200, 422);
        assertThat(results).filteredOn(s -> s.status() == 422).isNotEmpty(); // demand was about 16000 > 10000
        long paid = results.stream().filter(s -> s.status() == 200).mapToLong(Sent::amount).sum();
        assertThat(paid).isLessThanOrEqualTo(10_000);
        assertThat(balance(alice)).isEqualTo(10_000 - paid);
        for (int i = 0; i < bobs.size(); i++) {
            int index = i;
            long expected = results.stream().filter(s -> s.status() == 200 && s.to() == index).mapToLong(Sent::amount).sum();
            assertThat(balance(bobs.get(i))).isEqualTo(10_000 + expected);
        }
        assertLedgerConsistent();
    }

    @Test
    void ringOfAccountsSendingToEachOtherKeepsEveryBalanceAndNeverDeadlocks() throws Exception {
        List<TestUser> ring = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ring.add(user());
        }
        List<Callable<Integer>> sends = new ArrayList<>();
        for (int round = 0; round < 25; round++) {
            for (int i = 0; i < ring.size(); i++) {
                var from = ring.get(i);
                var to = ring.get((i + 1) % ring.size());
                sends.add(() -> send(from, to, "100").status());
            }
        }

        assertThat(inParallel(sends)).containsOnly(200);

        for (var member : ring) {
            assertThat(balance(member)).isEqualTo(10_000);
            assertThat(entriesOf(member)).isEqualTo(1 + 50); // welcome, 25 out, 25 in
        }
        assertLedgerConsistent();
    }

    @Test
    void manySendersIntoOneHotRecipientLoseNoUpdate() throws Exception {
        var hot = user();
        List<TestUser> senders = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            senders.add(user());
        }
        List<Callable<Integer>> sends = new ArrayList<>();
        for (var sender : senders) {
            for (int i = 0; i < 10; i++) {
                sends.add(() -> send(sender, hot, "7").status());
            }
        }

        assertThat(inParallel(sends)).containsOnly(200);

        assertThat(balance(hot)).isEqualTo(10_000 + 10 * 10 * 7);
        assertLedgerConsistent();
    }

    @Test
    void welcomeGrantsAndSendsMixedInParallelStayConsistent() throws Exception {
        List<TestUser> existing = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            existing.add(user());
        }
        long systemBefore = jdbc.sql("SELECT balance FROM accounts WHERE id = ?").param(SYSTEM).query(Long.class).single();
        List<Callable<Integer>> work = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            work.add(() -> {
                user();
                return 200;
            });
        }
        for (int round = 0; round < 15; round++) {
            for (int i = 0; i < existing.size(); i++) {
                var from = existing.get(i);
                var to = existing.get((i + 1) % existing.size());
                work.add(() -> send(from, to, "25").status());
            }
        }

        assertThat(inParallel(work)).containsOnly(200);

        long systemAfter = jdbc.sql("SELECT balance FROM accounts WHERE id = ?").param(SYSTEM).query(Long.class).single();
        assertThat(systemAfter).isEqualTo(systemBefore - 20 * 10_000);
        for (var member : existing) {
            assertThat(balance(member)).isEqualTo(10_000);
        }
        assertLedgerConsistent();
    }

    @Test
    void parallelSendsInBothDirectionsWithInsufficientFundsKeepTheSum() throws Exception {
        var alice = user();
        var bob = user();
        List<Callable<Integer>> sends = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            sends.add(() -> send(alice, bob, "1500").status());
            sends.add(() -> send(bob, alice, "1300").status());
        }

        assertThat(inParallel(sends)).containsOnly(200, 422);

        assertThat(balance(alice) + balance(bob)).isEqualTo(20_000);
        assertThat(balance(alice)).isGreaterThanOrEqualTo(0);
        assertThat(balance(bob)).isGreaterThanOrEqualTo(0);
        assertLedgerConsistent();
    }
}
