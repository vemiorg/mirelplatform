package jp.vemi.mirel.foundation.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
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

    // SAS issues high-entropy codes and JWTs. The stored digest must never itself be a usable credential.
    private static String digest(String value) {
        try {
            var bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return "sha256:" + HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private static OAuth2Authorization transform(OAuth2Authorization grant, String presented) {
        var builder = OAuth2Authorization.from(grant);
        var code = grant.getToken(OAuth2AuthorizationCode.class);
        if (code != null) {
            var token = code.getToken();
            String value = protectedValue(token.getTokenValue(), presented);
            builder.token(new OAuth2AuthorizationCode(value, token.getIssuedAt(), token.getExpiresAt()));
        }
        if (grant.getAccessToken() != null) {
            var token = grant.getAccessToken().getToken();
            String value = protectedValue(token.getTokenValue(), presented);
            builder.accessToken(new OAuth2AccessToken(token.getTokenType(), value, token.getIssuedAt(),
                token.getExpiresAt(), token.getScopes()));
        }
        return builder.build();
    }

    private static String protectedValue(String value, String presented) {
        if (presented != null) return digest(presented).equals(value) ? presented : value;
        return value.startsWith("sha256:") ? value : digest(value);
    }

    @Override public OAuth2Authorization findByToken(String token, OAuth2TokenType type) {
        if (type != null && "state".equals(type.getValue())) {
            var pending = super.findByToken(token, type);
            if (pending == null) return null;
            var ids = db.queryForList("""
                select id from oauth2_authorization where id = ?
                and mcp_created_at > current_timestamp - interval '5 minutes'
                """, String.class, pending.getId());
            return ids.isEmpty() ? null : pending;
        }
        if (type != null && !"code".equals(type.getValue()) && !OAuth2TokenType.ACCESS_TOKEN.equals(type))
            return null;
        var match = super.findByToken(digest(token), type);
        if (match == null || match.getToken(digest(token)) == null) return null;
        // Restore only the credential the caller already supplied, for SAS invalidation and revocation.
        return transform(match, token);
    }

    /** Run in bounded batches on the dedicated MCP authorization schema. Consent is independent. */
    public int purgeExpired(int limit) {
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Batch must be 1..1000");
        return db.update("""
            delete from oauth2_authorization where id in (
                select id from oauth2_authorization
                where coalesce(access_token_expires_at, authorization_code_expires_at,
                    mcp_created_at + interval '5 minutes') <= current_timestamp
                order by mcp_created_at limit ? for update skip locked
            )
            """, limit);
    }

    @Override public void save(OAuth2Authorization original) {
        if (original.getRefreshToken() != null) throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
        var grant = transform(original, null);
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
