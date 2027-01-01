package jp.vemi.mirel.foundation.mcp;

import org.springframework.core.env.Environment;

/** Configuration seam for the dedicated MCP database pool (not the JPA datasource). */
record McpPoolSettings(int maximumPoolSize, int minimumIdle, long connectionTimeoutMs) {
    McpPoolSettings {
        if (maximumPoolSize < 1 || minimumIdle < 0 || minimumIdle > maximumPoolSize
                || connectionTimeoutMs < 250) {
            throw new IllegalArgumentException("Invalid MCP database pool settings");
        }
    }

    static McpPoolSettings defaults() {
        return new McpPoolSettings(4, 0, 5000);
    }

    static McpPoolSettings from(Environment env) {
        var defaults = defaults();
        return new McpPoolSettings(
            env.getProperty("mirel.mcp.db.pool.max", Integer.class, defaults.maximumPoolSize()),
            env.getProperty("mirel.mcp.db.pool.min-idle", Integer.class, defaults.minimumIdle()),
            env.getProperty("mirel.mcp.db.pool.connection-timeout-ms", Long.class, defaults.connectionTimeoutMs()));
    }
}
