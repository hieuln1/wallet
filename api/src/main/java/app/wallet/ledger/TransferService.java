// nexxo-fp: 9e1e6025
package app.wallet.ledger;

import app.wallet.common.ApiException;
import app.wallet.common.AuditLog;
import app.wallet.common.CurrentUser;
import app.wallet.common.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class TransferService {
    record Result(TransferItem transfer, String balance) {}

    record Page(List<TransferItem> items, String nextCursor) {}

    private static final long MAX_CENTS = 1_000_000;
    private static final int MAX_NOTE_LENGTH = 140;
    private static final int PAGE_SIZE = 20;
    private static final Pattern CENTS = Pattern.compile("[1-9][0-9]{0,6}");
    private static final Pattern CURSOR = Pattern.compile("[0-9]{1,18}");
    private static final Pattern KEY =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final LedgerMapper mapper;
    private final Posting posting;
    private final AuditLog audit;

    TransferService(LedgerMapper mapper, Posting posting, AuditLog audit) {
        this.mapper = mapper;
        this.posting = posting;
        this.audit = audit;
    }

    /**
     * Moves money once per idempotency key. A failure rolls everything back, so the key stays unused.
     * Read committed is needed: a replay must see the transfer that a parallel request just committed.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Result send(CurrentUser sender, String idempotencyKey, TransferRequest request) {
        // A UUID can never collide with the "welcome:" keys.
        if (!KEY.matcher(idempotencyKey).matches()) {
            throw invalid("Idempotency-Key must be a UUID");
        }
        String key = UUID.fromString(idempotencyKey).toString();
        String to = Handles.normalise(request.to() instanceof String text ? text : null).orElseThrow(() -> invalid("Invalid recipient"));
        long amount = cents(request.amount());
        if (request.note() != null && !(request.note() instanceof String)) {
            throw invalid("Note must be text");
        }
        String note = note((String) request.note());

        var recipient = mapper.findRecipient(to);
        if (recipient == null) {
            throw new ApiException(ErrorCode.RECIPIENT_NOT_FOUND, "No user with that handle");
        }
        if (recipient.userId().equals(sender.id())) {
            throw invalid("You cannot send money to yourself");
        }

        UUID account = mapper.findAccountId(sender.id());
        String requestHash = Hashes.sha256(to + "|" + amount + "|" + note);
        var transfer = new LedgerMapper.NewTransfer(
                UUID.randomUUID(), "transfer", sender.id(), key, requestHash,
                account, recipient.accountId(), amount, note);

        UUID transferId = transfer.id();
        if (posting.post(transfer)) {
            audit.record(sender.id(), "transfer", Map.of(
                    "transferId", transferId.toString(), "to", to, "amount", Long.toString(amount)));
        } else {
            var original = mapper.findTransfer(sender.id(), key);
            if (!original.requestHash().equals(requestHash)) {
                throw new ApiException(
                        ErrorCode.IDEMPOTENCY_MISMATCH, "That Idempotency-Key was used for a different transfer");
            }
            transferId = original.id();
        }
        // A new send and a replay read the same rows, so both give the same response.
        TransferItem item = TransferItem.of(mapper.findEntry(transferId, account));
        return new Result(item, item.balanceAfter());
    }

    @Transactional(readOnly = true)
    Page history(CurrentUser user, String cursor) {
        Long before = null;
        if (cursor != null) {
            if (!CURSOR.matcher(cursor).matches()) {
                throw invalid("Invalid cursor");
            }
            before = Long.parseLong(cursor);
        }
        // One row more than a page tells whether another page follows.
        List<EntryRow> rows = mapper.findEntries(mapper.findAccountId(user.id()), before, PAGE_SIZE + 1);
        String next = null;
        if (rows.size() > PAGE_SIZE) {
            rows = rows.subList(0, PAGE_SIZE);
            next = Long.toString(rows.getLast().entryId());
        }
        return new Page(rows.stream().map(TransferItem::of).toList(), next);
    }

    private static long cents(Object raw) {
        if (raw instanceof String digits && CENTS.matcher(digits).matches()) {
            long amount = Long.parseLong(digits);
            if (amount <= MAX_CENTS) {
                return amount;
            }
        }
        throw invalid("Amount must be 1 to " + MAX_CENTS + " cents, as a string of digits");
    }

    private static String note(String raw) {
        if (raw == null) {
            return "";
        }
        // Postgres cannot store NUL or half of a surrogate pair.
        if (raw.codePointCount(0, raw.length()) > MAX_NOTE_LENGTH
                || raw.codePoints().anyMatch(c -> c == 0 || (c >= 0xD800 && c <= 0xDFFF))) {
            throw invalid("Note must be at most " + MAX_NOTE_LENGTH + " characters of text");
        }
        return raw;
    }

    private static ApiException invalid(String message) {
        return new ApiException(ErrorCode.INVALID_INPUT, message);
    }
}
