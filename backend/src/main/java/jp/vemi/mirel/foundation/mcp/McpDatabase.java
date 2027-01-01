package jp.vemi.mirel.foundation.mcp;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Keep the OAuth pool and transactions separate from the application's JPA datasource. */
final class McpDatabase implements AutoCloseable {
    private final HikariDataSource pool = new HikariDataSource();
    final JdbcTemplate db;
    final TransactionTemplate tx;

    McpDatabase(String url, String user, String password) {
        this(url, user, password, McpPoolSettings.defaults());
    }

    McpDatabase(String url, String user, String password, McpPoolSettings settings) {
        if (!url.startsWith("jdbc:postgresql://") || user.isBlank() || password.isBlank())
            throw new IllegalArgumentException("Dedicated MCP PostgreSQL credentials required");
        pool.setJdbcUrl(url);
        pool.setUsername(user);
        pool.setPassword(password);
        pool.setSchema("mirel_mcp");
        pool.setMaximumPoolSize(settings.maximumPoolSize());
        pool.setMinimumIdle(settings.minimumIdle());
        pool.setConnectionTimeout(settings.connectionTimeoutMs());
        db = new JdbcTemplate(pool);
        tx = new TransactionTemplate(new JdbcTransactionManager(pool));
        try {
            if (!"mirel_mcp".equals(db.queryForObject("select current_schema()", String.class)))
                throw new IllegalStateException("Missing MCP schema");
            db.execute("""
                select a.mcp_created_at, p.settings_sha256, c.authorities
                from oauth2_authorization a, mcp_publication p, oauth2_authorization_consent c where false
                """);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    @Override public void close() { pool.close(); }
}
