// nexxo-fp: 4173f838
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Attacks on the amount and on the shape of the JSON body. All regression unless the name says a bug. */
class AmountAttackTest extends AttackBase {

    @ParameterizedTest
    @ValueSource(strings = {
        "0", "-1", "007", "01", "1e3", "1E3", "1.0", "1.", ".5", " 5", "5 ", "5\n", "\t5", "+5", "０", "５", "５００",
        "٥", "५", "1_000", "1,000", "0x10", "0b1", "1000001", "1000000000", "9999999", "10000000",
        "9223372036854775807", "9223372036854775808", "18446744073709551616", "-9223372036854775808",
        "99999999999999999999999999", "NaN", "Infinity", "", " ", "five", "5$", "$5", "5\u0000", "5​"
    })
    void badAmountStringsAreRefusedAndNothingMoves(String amount) {
        var alice = user();
        var bob = user();

        var response = send(alice, key(), body(bob.handle(), amount));

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.errorCode()).isEqualTo("invalid_input");
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(balance(bob)).isEqualTo(10_000);
    }

    @Test
    void fourHundredDigitAmountIsRefused() {
        var alice = user();
        var bob = user();
        for (String amount : new String[] {"9".repeat(400), "1" + "0".repeat(399), "0".repeat(400), "1".repeat(100_000)}) {
            var response = send(alice, key(), body(bob.handle(), amount));
            assertThat(response.status()).isEqualTo(400);
        }
        assertThat(transfersSentBy(alice)).isZero();
    }

    static Stream<String> nonStringAmounts() {
        return Stream.of("5", "100", "1e3", "1E3", "5.0", "5.5", "0", "-5", "true", "false", "null", "[]", "[\"5\"]",
                "{}", "{\"v\":\"5\"}", "99999999999999999999999999", "1e400", "-0", "0.1", "9223372036854775807");
    }

    @ParameterizedTest
    @MethodSource("nonStringAmounts")
    void jsonValuesThatAreNotStringsAreRefused(String literal) {
        var alice = user();
        var bob = user();

        var response = postRaw(alice, key(), "{\"to\":\"" + bob.handle() + "\",\"amount\":" + literal + "}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(bob)).isEqualTo(10_000);
    }

    @Test
    void missingAndNullFieldsAreRefused() {
        var alice = user();
        var bob = user();
        String to = bob.handle();
        for (String raw : new String[] {
            "{}", "{\"to\":\"" + to + "\"}", "{\"amount\":\"5\"}", "{\"to\":null,\"amount\":\"5\"}",
            "{\"to\":\"" + to + "\",\"amount\":null}", "{\"to\":5,\"amount\":\"5\"}", "{\"to\":[\"" + to + "\"],\"amount\":\"5\"}",
            "{\"to\":{\"h\":\"" + to + "\"},\"amount\":\"5\"}", "[]", "null", "\"x\"", "5", "", "{", "{\"to\":\"" + to + "\","
        }) {
            var response = postRaw(alice, key(), raw);
            assertThat(response.status()).as(raw).isBetween(400, 499);
            assertThat(response.status()).as(raw).isNotEqualTo(500);
        }
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10_000);
    }

    @Test
    void noteThatIsAnArrayOrObjectIsRefused() {
        var alice = user();
        var bob = user();
        for (String note : new String[] {"[]", "{}", "[\"a\"]"}) {
            var response = postRaw(alice, key(), "{\"to\":\"" + bob.handle() + "\",\"amount\":\"5\",\"note\":" + note + "}");
            assertThat(response.status()).as(note).isBetween(400, 499);
        }
        assertThat(transfersSentBy(alice)).isZero();
    }

    /** BUG (small): Jackson turns a JSON number or boolean into a string, so they are accepted as a note. */
    @Test
    void aNonStringNoteIsRefusedNotCoercedToText() {
        var alice = user();
        var bob = user();
        for (String note : new String[] {"12345", "true", "1.5"}) {
            var response = postRaw(alice, key(), "{\"to\":\"" + bob.handle() + "\",\"amount\":\"5\",\"note\":" + note + "}");
            assertThat(response.status()).as(note).isBetween(400, 499);
        }
    }

    /** BUG (small): the same coercion lets a JSON number name a recipient whose handle is all digits. */
    @Test
    void aNumericRecipientIsRefusedNotCoercedToAHandle() {
        var alice = user();
        String digits = "9" + Long.toString(System.nanoTime()).substring(0, 9);
        user(digits);
        var response = postRaw(alice, key(), "{\"to\":" + digits + ",\"amount\":\"5\"}");
        assertThat(response.status()).isBetween(400, 499);
    }

    @Test
    void wrongContentTypeIsRefused() {
        var alice = user();
        var bob = user();
        var raw = "{\"to\":\"" + bob.handle() + "\",\"amount\":\"5\"}";
        for (var type : new org.springframework.http.MediaType[] {
            org.springframework.http.MediaType.TEXT_PLAIN, org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED,
            org.springframework.http.MediaType.APPLICATION_XML
        }) {
            assertThat(postRaw(alice, key(), raw, type).status()).as(type.toString()).isBetween(400, 499);
        }
        assertThat(transfersSentBy(alice)).isZero();
    }

    /**
     * BUG candidate: with a duplicated key a parser keeps the last value, a proxy or log may see the first. The
     * server must refuse an ambiguous body instead of choosing one. If this fails the server picked a value.
     */
    @Test
    void duplicateJsonKeysInTheBodyAreRefused() {
        var alice = user();
        var bob = user();
        var carol = user();

        var amounts = postRaw(alice, key(), "{\"to\":\"" + bob.handle() + "\",\"amount\":\"1\",\"amount\":\"9000\"}");
        var recipients = postRaw(alice, key(),
                "{\"to\":\"" + bob.handle() + "\",\"to\":\"" + carol.handle() + "\",\"amount\":\"1\"}");

        assertThat(amounts.status()).as("duplicate amount").isEqualTo(400);
        assertThat(recipients.status()).as("duplicate recipient").isEqualTo(400);
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void extraFieldsCannotChangeTheSenderOrTheAmount() {
        var alice = user();
        var bob = user();
        var carol = user();

        var response = postRaw(alice, key(), "{\"to\":\"" + bob.handle() + "\",\"amount\":\"5\",\"from\":\"" + carol.handle()
                + "\",\"initiator\":\"" + carol.id() + "\",\"balance\":\"999999\",\"kind\":\"welcome\"}");

        assertThat(response.status()).isIn(200, 400);
        if (response.status() == 200) {
            assertThat(balance(alice)).isEqualTo(9_995);
            assertThat(balance(carol)).isEqualTo(10_000);
        }
        assertLedgerConsistent();
    }

    @Test
    void limitsAreInclusive() {
        var alice = user();
        var bob = user();
        fund(alice, 1_000_000);

        assertThat(send(alice, key(), body(bob.handle(), "1")).status()).isEqualTo(200);
        assertThat(send(alice, key(), body(bob.handle(), "1000000")).status()).isEqualTo(200);
        assertThat(send(alice, key(), body(bob.handle(), "1000001")).status()).isEqualTo(400);

        assertThat(balance(alice)).isEqualTo(10_000 + 1_000_000 - 1 - 1_000_000);
        assertThat(balance(bob)).isEqualTo(10_000 + 1 + 1_000_000);
        assertLedgerConsistent();
    }

    @Test
    void sendingEverythingLeavesZeroAndTheNextCentIsRefused() {
        var alice = user();
        var bob = user();

        assertThat(send(alice, key(), body(bob.handle(), "10000")).status()).isEqualTo(200);
        assertThat(send(alice, key(), body(bob.handle(), "1")).errorCode()).isEqualTo("insufficient_funds");

        assertThat(balance(alice)).isZero();
        assertLedgerConsistent();
    }
}
