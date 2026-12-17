// nexxo-fp: de262053
package app.wallet.ledger;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

final class Handles {
    private static final Pattern VALID = Pattern.compile("[a-z0-9_]{3,20}");

    private Handles() {}

    /** Trimmed and lowercased; empty if that is not a possible handle (ASCII only, so no look-alikes). */
    static Optional<String> normalise(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String stripped = raw.strip();
        // Lowercasing is not safe on all of Unicode: the Kelvin sign (U+212A) becomes an ASCII "k".
        if (!stripped.chars().allMatch(c -> c < 128)) {
            return Optional.empty();
        }
        String handle = stripped.toLowerCase(Locale.ROOT);
        return VALID.matcher(handle).matches() ? Optional.of(handle) : Optional.empty();
    }
}
