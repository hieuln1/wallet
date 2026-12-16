// nexxo-fp: 7b1f4edd
package app.wallet.common;

import java.util.UUID;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface AuditMapper {
    @Insert("INSERT INTO audit_events (user_id, action, detail) VALUES (#{userId}, #{action}, CAST(#{detail} AS jsonb))")
    void insert(UUID userId, String action, String detail);
}
