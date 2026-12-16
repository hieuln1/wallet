// nexxo-fp: 8e1ee1bd
package app.wallet.auth;

import app.wallet.common.ErrorCode;
import app.wallet.common.ErrorResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/** Writes the standard error body from filters, where ApiErrorHandler does not reach. */
record ErrorWriter(JsonMapper json) {
    void write(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json.writeValueAsString(ErrorResponse.of(code, message)));
    }
}
