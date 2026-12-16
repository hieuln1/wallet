// nexxo-fp: fdf1e798
package app.wallet.ledger;

import app.wallet.common.AuditLog;
import app.wallet.common.WelcomeGrant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class LedgerWelcomeGrant implements WelcomeGrant {
    private static final long AMOUNT_CENTS = 10_000;

    private final LedgerMapper mapper;
    private final Posting posting;
    private final AuditLog audit;

    LedgerWelcomeGrant(LedgerMapper mapper, Posting posting, AuditLog audit) {
        this.mapper = mapper;
        this.posting = posting;
        this.audit = audit;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void grantWelcome(UUID userId) {
        UUID account = UUID.randomUUID();
        mapper.insertAccount(account, userId);
        String key = "welcome:" + userId;
        var transfer = new LedgerMapper.NewTransfer(
                UUID.randomUUID(), "welcome", userId, key, Hashes.sha256(key),
                Posting.SYSTEM_ACCOUNT, account, AMOUNT_CENTS, "");
        if (!posting.post(transfer)) {
            throw new IllegalStateException("Welcome money already granted");
        }
        audit.record(userId, "welcome_grant", Map.of("transferId", transfer.id().toString()));
    }
}
