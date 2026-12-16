// nexxo-fp: b1a4fd14
package app.wallet.ledger;

import app.wallet.common.ApiException;
import app.wallet.common.CurrentUser;
import app.wallet.common.ErrorCode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class LedgerController {
    record Me(String handle, String balance) {}

    record Handle(String handle) {}

    private final LedgerMapper mapper;
    private final TransferService transfers;

    LedgerController(LedgerMapper mapper, TransferService transfers) {
        this.mapper = mapper;
        this.transfers = transfers;
    }

    @GetMapping("/me")
    Me me(@AuthenticationPrincipal CurrentUser user) {
        long balance = mapper.findBalance(mapper.findAccountId(user.id()));
        return new Me(user.handle(), Long.toString(balance));
    }

    @GetMapping("/recipients/{handle}")
    Handle recipient(@PathVariable String handle) {
        return Handles.normalise(handle)
                .map(mapper::findRecipient)
                .map(found -> new Handle(found.handle()))
                .orElseThrow(() -> new ApiException(ErrorCode.RECIPIENT_NOT_FOUND, "No user with that handle"));
    }

    @PostMapping("/transfers")
    TransferService.Result send(
            @AuthenticationPrincipal CurrentUser user,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody TransferRequest request) {
        return transfers.send(user, idempotencyKey, request);
    }

    @GetMapping("/transfers")
    TransferService.Page history(
            @AuthenticationPrincipal CurrentUser user, @RequestParam(required = false) String cursor) {
        return transfers.history(user, cursor);
    }
}
