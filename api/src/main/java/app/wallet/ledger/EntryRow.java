// nexxo-fp: 9637f0f8
package app.wallet.ledger;

import java.time.Instant;
import java.util.UUID;

/** One account's entry joined with its transfer. The amount is signed. */
record EntryRow(
        long entryId,
        UUID transferId,
        long amount,
        long balanceAfter,
        String counterparty,
        String note,
        Instant createdAt) {}
