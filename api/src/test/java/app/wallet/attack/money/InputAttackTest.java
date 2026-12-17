// nexxo-fp: 4a989f43
package app.wallet.attack.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Recipient handles and notes. */
class InputAttackTest extends AttackBase {

    private String note(Object note) {
        return json.writeValueAsString(note);
    }

    private Response sendWithNote(app.wallet.support.TestUsers.TestUser from, String key, String to, String amount, Object note) {
        return postRaw(from, key, "{\"to\":" + note(to) + ",\"amount\":\"" + amount + "\",\"note\":" + note(note) + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"%s", "%S", " %s", "%s ", "\t%s\n", " %s ", "Z%s"})
    void caseAndWhitespaceVariantsOfARealHandleReachTheSamePerson(String pattern) {
        var alice = user();
        String handle = "zq" + suffix();
        var bob = user(handle);
        String spelled = pattern.equals("Z%s") ? "Z" + handle.substring(1) : pattern.formatted(handle);

        var response = send(alice, key(), body(spelled, "10"));

        assertThat(response.status()).as(spelled).isEqualTo(200);
        assertThat(balance(bob)).isEqualTo(10_010);
        assertThat(response.body().path("transfer").path("counterparty").asString()).isEqualTo(handle);
    }

    @ParameterizedTest
    @MethodSource("lookAlikes")
    void lookAlikeHandlesAreNotTheRealUser(String lookAlike) {
        var alice = user();
        String handle = "k" + suffix();
        var bob = user(handle);
        String attempt = lookAlike.replace("@", handle.substring(1));

        var response = send(alice, key(), body(attempt, "10"));

        assertThat(response.status()).as(attempt).isIn(400, 404);
        assertThat(balance(bob)).isEqualTo(10_000);
        assertThat(transfersSentBy(alice)).isZero();
    }

    static Stream<String> lookAlikes() {
        return Stream.of("К@", "ｋ@", "k@́", "k​@", "k@\u0000", "ĸ@", "k @", "k @", "k-@", "%6b@");
    }

    /** The Kelvin sign (U+212A) lowercases to ASCII k, so it resolves to the real user "k...". */
    @Test
    void kelvinSignDoesNotResolveToTheAsciiHandle() {
        var alice = user();
        String handle = "k" + suffix();
        var bob = user(handle);
        String attempt = "K" + handle.substring(1);

        var response = send(alice, key(), body(attempt, "10"));
        var lookup = get(alice, "/api/recipients/" + attempt);

        assertThat(response.status()).as("sending to a look-alike handle").isIn(400, 404);
        assertThat(lookup.status()).as("recipient lookup of a look-alike handle").isEqualTo(404);
        assertThat(balance(bob)).isEqualTo(10_000);
    }

    @Test
    void invalidHandleShapesAreRefused() {
        var alice = user();
        for (String to : new String[] {"", " ", "ab", "a".repeat(21), "a b c", "bob;drop", "bob'--", "b%6fb", "../x", "a".repeat(5000)}) {
            var response = send(alice, key(), body(to, "10"));
            assertThat(response.status()).as(to).isBetween(400, 404);
        }
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void sendingToYourselfInAnySpellingIsRefused() {
        String handle = "s" + suffix();
        var alice = user(handle);
        for (String to : new String[] {handle, handle.toUpperCase(), " " + handle + " "}) {
            assertThat(send(alice, key(), body(to, "10")).status()).as(to).isEqualTo(400);
        }
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(transfersSentBy(alice)).isZero();
    }

    @Test
    void recipientLookupSurvivesHostilePaths() {
        var alice = user();
        for (String path : new String[] {"%20", "..%2Fme", "a%00b", "%C0%AF", "%ED%A0%80", "x".repeat(10_000), "bob%0d%0aX:1", "%E2%84%AA"}) {
            var response = get(alice, "/api/recipients/" + path);
            assertThat(response.status()).as(path).isBetween(400, 404);
        }
    }

    @Test
    void noteOfExactly140AndOf141Characters() {
        var alice = user();
        var bob = user();
        assertThat(sendWithNote(alice, key(), bob.handle(), "1", "a".repeat(140)).status()).isEqualTo(200);
        String key = key();
        assertThat(sendWithNote(alice, key, bob.handle(), "1", "a".repeat(141)).status()).isEqualTo(400);
        // The refused request must not use up the key.
        assertThat(sendWithNote(alice, key, bob.handle(), "1", "a".repeat(140)).status()).isEqualTo(200);
        assertThat(transfersSentBy(alice)).isEqualTo(2);
    }

    @Test
    void emojiCountAsOneCharacterEach() {
        var alice = user();
        var bob = user();
        String emoji140 = "😀".repeat(140); // 280 UTF-16 units, 140 characters
        String emoji141 = "😀".repeat(141);

        var ok = sendWithNote(alice, key(), bob.handle(), "1", emoji140);
        var tooLong = sendWithNote(alice, key(), bob.handle(), "1", emoji141);

        assertThat(ok.status()).isEqualTo(200);
        assertThat(ok.body().path("transfer").path("note").asString()).isEqualTo(emoji140);
        assertThat(tooLong.status()).isEqualTo(400);
        assertThat(jdbc.sql("SELECT note FROM transfers WHERE id = ?::uuid")
                        .param(ok.body().path("transfer").path("id").asString())
                        .query(String.class)
                        .single())
                .isEqualTo(emoji140);
    }

    @Test
    void controlCharactersAndMarkupAreStoredVerbatimOrRefusedNeverBroken() {
        var alice = user();
        var bob = user();
        String[] notes = {"line1\nline2\r\n\ttab", "<script>alert(1)</script>", "'; DROP TABLE entries; --", "\u0001\u001f\u007f",
            "‮evil", "é ‍👨‍👩‍👧", "￿￾", "😀", "  spaces  ", "%s%n${jndi:x}"};
        for (String note : notes) {
            var response = sendWithNote(alice, key(), bob.handle(), "1", note);
            assertThat(response.status()).as(note).isEqualTo(200);
            assertThat(response.body().path("transfer").path("note").asString()).as(note).isEqualTo(note);
        }
        var history = get(alice, "/api/transfers");
        assertThat(history.body().path("items").get(0).path("note").asString()).isEqualTo(notes[notes.length - 1]);
        assertLedgerConsistent();
    }

    @Test
    void nulCharacterAndLoneSurrogatesAreCleanRefusalsAndLeaveNoTrace() {
        var alice = user();
        var bob = user();
        for (String escaped : new String[] {"\\u0000", "\\ud800", "\\udc00", "a\\u0000b", "\\ud83d", "x\\ude00y"}) {
            String key = key();
            var response = postRaw(alice, key, "{\"to\":\"" + bob.handle() + "\",\"amount\":\"1\",\"note\":\"" + escaped + "\"}");
            assertThat(response.status()).as(escaped).isBetween(400, 499);
        }
        assertThat(transfersSentBy(alice)).isZero();
        assertThat(balance(alice)).isEqualTo(10_000);
    }

    @Test
    void absentNullAndEmptyNotesAllWork() {
        var alice = user();
        var bob = user();
        assertThat(send(alice, key(), body(bob.handle(), "1")).body().path("transfer").path("note").asString()).isEmpty();
        assertThat(sendWithNote(alice, key(), bob.handle(), "1", null).status()).isEqualTo(200);
        assertThat(sendWithNote(alice, key(), bob.handle(), "1", "").status()).isEqualTo(200);
    }
}
