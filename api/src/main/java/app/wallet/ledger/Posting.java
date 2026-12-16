// nexxo-fp: 972d5718
package app.wallet.ledger;

import app.wallet.common.ApiException;
import app.wallet.common.ErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The only code that moves money: a transfer row, two entries and two balances. */
@Component
class Posting {
    static final UUID SYSTEM_ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final LedgerMapper mapper;

    Posting(LedgerMapper mapper) {
        this.mapper = mapper;
    }

    /** Returns false, having changed nothing, if the initiator already used the idempotency key. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean post(LedgerMapper.NewTransfer transfer) {
        if (mapper.insertTransfer(transfer) == 0) {
            return false;
        }
        UUID from = transfer.fromAccount();
        UUID to = transfer.toAccount();
        // Lock one account at a time in the same order everywhere, so opposing transfers cannot deadlock.
        boolean fromFirst = from.toString().compareTo(to.toString()) < 0;
        long first = mapper.lockBalance(fromFirst ? from : to);
        long second = mapper.lockBalance(fromFirst ? to : from);

        long fromBalance = Math.subtractExact(fromFirst ? first : second, transfer.amount());
        long toBalance = Math.addExact(fromFirst ? second : first, transfer.amount());
        if (fromBalance < 0 && !from.equals(SYSTEM_ACCOUNT)) {
            throw new ApiException(ErrorCode.INSUFFICIENT_FUNDS, "Not enough funds");
        }
        mapper.insertEntry(transfer.id(), from, Math.negateExact(transfer.amount()), fromBalance);
        mapper.insertEntry(transfer.id(), to, transfer.amount(), toBalance);
        mapper.updateBalance(from, fromBalance);
        mapper.updateBalance(to, toBalance);
        return true;
    }
}
