package jp.vemi.mirel.foundation.mcp;

import java.util.List;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;

/** Spring Authorization Server JDBC schema. Never project code or token values into the UI. */
public record McpConnections(JdbcOperations db, TransactionOperations transactions) {
    List<String> clients(Owner owner) {
        return db.queryForList("""
            select c.client_id from oauth2_registered_client c
            where c.id in (
              select registered_client_id from oauth2_authorization_consent where principal_name = ?
              union
              select registered_client_id from oauth2_authorization
                where principal_name = ? and access_token_expires_at > current_timestamp
            ) order by c.client_id
            """, String.class, owner.name(), owner.name());
    }

    boolean disconnect(Owner owner, String clientId) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var ids = db.queryForList("select id from oauth2_registered_client where client_id = ?",
                String.class, clientId);
            if (ids.size() != 1) return false;
            int count = db.update("""
                delete from oauth2_authorization where principal_name = ? and registered_client_id = ?
                """, owner.name(), ids.getFirst());
            count += db.update("""
                delete from oauth2_authorization_consent where principal_name = ? and registered_client_id = ?
                """, owner.name(), ids.getFirst());
            return count > 0;
        }));
    }
}
