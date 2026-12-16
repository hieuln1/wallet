// nexxo-fp: 508622ab
package app.wallet.ledger;

/** The amount is typed as Object so that a JSON number is refused instead of converted. */
record TransferRequest(String to, Object amount, String note) {}
