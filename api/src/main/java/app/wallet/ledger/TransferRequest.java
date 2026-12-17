// nexxo-fp: 508622ab
package app.wallet.ledger;

/**
 * Every field is typed as Object so that a JSON number or boolean is refused instead of being converted to text
 * (Jackson would turn 5 into "5"). TransferService accepts only strings.
 */
record TransferRequest(Object to, Object amount, Object note) {}
