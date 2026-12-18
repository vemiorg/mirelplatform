package jp.vemi.mirel.foundation.mcp;

import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.support.TransactionOperations;

/** Serialize token writes against disconnect. The standard JDBC save inserts missing rows. */
public final class McpJdbcGrants extends JdbcOAuth2AuthorizationService {
    private final JdbcOperations db;
    private final TransactionOperations transactions;

    public McpJdbcGrants(JdbcOperations db, RegisteredClientRepository clients, TransactionOperations transactions) {
        super(db, clients);
        this.db = db;
        this.transactions = transactions;
    }

    @Override public void save(OAuth2Authorization grant) {
        if (grant.getAccessToken() == null) {
            super.save(grant);
            return;
        }
        transactions.executeWithoutResult(status -> {
            var rows = db.queryForList("select id from oauth2_authorization where id = ? for update",
                String.class, grant.getId());
            if (rows.isEmpty()) throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
            var previous = findById(grant.getId());
            if (grant.getAccessToken().isActive() && (previous.getAccessToken() != null
                    || previous.getToken(OAuth2AuthorizationCode.class) == null
                    || !previous.getToken(OAuth2AuthorizationCode.class).isActive()))
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
            super.save(grant);
        });
    }
}
