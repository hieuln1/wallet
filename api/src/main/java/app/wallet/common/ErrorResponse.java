// nexxo-fp: 0bf253af
package app.wallet.common;

/** The error body: {"error":{"code","message"}}. Filters use it too. */
public record ErrorResponse(Detail error) {
    public record Detail(String code, String message) {}

    public static ErrorResponse of(ErrorCode code, String message) {
        return new ErrorResponse(new Detail(code.code(), message));
    }
}
