// nexxo-fp: 4f50cc73
package app.wallet.ledger;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface LedgerMapper {
    record Recipient(UUID userId, String handle, UUID accountId) {}

    record StoredTransfer(UUID id, String requestHash) {}

    record NewTransfer(
            UUID id,
            String kind,
            UUID initiatorId,
            String idempotencyKey,
            String requestHash,
            UUID fromAccount,
            UUID toAccount,
            long amount,
            String note) {}

    void insertAccount(UUID id, UUID userId);

    UUID findAccountId(UUID userId);

    long findBalance(UUID accountId);

    Recipient findRecipient(String handle);

    /** Returns 0 if this initiator already used the idempotency key. */
    int insertTransfer(NewTransfer transfer);

    StoredTransfer findTransfer(UUID initiatorId, String idempotencyKey);

    /** Returns the balance and keeps the row locked until commit. */
    long lockBalance(UUID accountId);

    void updateBalance(UUID accountId, long balance);

    void insertEntry(UUID transferId, UUID accountId, long amount, long balanceAfter);

    EntryRow findEntry(UUID transferId, UUID accountId);

    /** Newest first; before is an exclusive entry id, or null for the first page. */
    List<EntryRow> findEntries(UUID accountId, Long before, int limit);
}
