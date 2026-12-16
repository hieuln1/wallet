// nexxo-fp: 91a18a7a
package app.wallet.common;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class MyBatisAuditLog implements AuditLog {
    private final AuditMapper mapper;
    private final JsonMapper json;

    MyBatisAuditLog(AuditMapper mapper, JsonMapper json) {
        this.mapper = mapper;
        this.json = json;
    }

    @Override
    public void record(UUID userId, String action, Map<String, String> detail) {
        mapper.insert(userId, action, json.writeValueAsString(detail));
    }
}
