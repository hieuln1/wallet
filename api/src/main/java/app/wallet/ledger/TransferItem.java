// nexxo-fp: 9540afef
package app.wallet.ledger;

import java.time.Instant;
import java.util.UUID;

/** A transfer as one of its two parties sees it. Money is a digit string of cents. */
record TransferItem(
        UUID id,
        String direction,
        String counterparty,
        String amount,
        String note,
        String balanceAfter,
        Instant createdAt) {

    static TransferItem of(EntryRow row) {
        return new TransferItem(
                row.transferId(),
                row.amount() < 0 ? "out" : "in",
                row.counterparty(),
                Long.toString(Math.absExact(row.amount())),
                row.note(),
                Long.toString(row.balanceAfter()),
                row.createdAt());
    }
}
