// nexxo-fp: c17ef559
package app.wallet.common;

import java.util.UUID;

/**
 * Creates the user's account and grants the demo money. Implemented by the ledger.
 * Must run inside the caller's transaction (Propagation.MANDATORY).
 */
public interface WelcomeGrant {
    void grantWelcome(UUID userId);
}
