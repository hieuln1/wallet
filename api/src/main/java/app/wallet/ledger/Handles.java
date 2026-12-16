// nexxo-fp: de262053
package app.wallet.ledger;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

final class Handles {
    private static final Pattern VALID = Pattern.compile("[a-z0-9_]{3,20}");

    private Handles() {}

    /** Trimmed and lowercased; empty if that is not a possible handle. */
    static Optional<String> normalise(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String handle = raw.strip().toLowerCase(Locale.ROOT);
        return VALID.matcher(handle).matches() ? Optional.of(handle) : Optional.empty();
    }
}
