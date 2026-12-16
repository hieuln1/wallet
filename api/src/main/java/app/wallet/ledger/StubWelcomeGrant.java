// nexxo-fp: 80ba3a5b
package app.wallet.ledger;

import app.wallet.common.WelcomeGrant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Placeholder so the app starts. Task A deletes it. */
@Component
class StubWelcomeGrant implements WelcomeGrant {
    @Override
    public void grantWelcome(UUID userId) {}
}
