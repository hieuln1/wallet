// nexxo-fp: d4a7f1e8
package app.wallet.common;

import java.util.Map;
import java.util.UUID;

/** Append-only record of changes. Never pass secrets in the detail. */
public interface AuditLog {
    void record(UUID userId, String action, Map<String, String> detail);
}
