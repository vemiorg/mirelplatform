package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class McpPoolSettingsTest {
    @Test void preservesExistingDefaults() {
        assertEquals(new McpPoolSettings(4, 0, 5000), McpPoolSettings.from(new MockEnvironment()));
    }

    @Test void acceptsExplicitExternalSettings() {
        var env = new MockEnvironment()
            .withProperty("mirel.mcp.db.pool.max", "3")
            .withProperty("mirel.mcp.db.pool.min-idle", "1")
            .withProperty("mirel.mcp.db.pool.connection-timeout-ms", "8000");
        assertEquals(new McpPoolSettings(3, 1, 8000), McpPoolSettings.from(env));
    }

    @Test void readsCloudRunEnvironmentVariables() {
        var env = new MockEnvironment();
        env.getPropertySources().addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(
            "cloudrun", java.util.Map.of("MIREL_MCP_DB_POOL_MAX", "3",
                "MIREL_MCP_DB_POOL_MIN_IDLE", "1", "MIREL_MCP_DB_POOL_CONNECTION_TIMEOUT_MS", "8000")));
        assertEquals(new McpPoolSettings(3, 1, 8000), McpPoolSettings.from(env));
    }

    @Test void rejectsInvalidBoundsAndMalformedProperties() {
        assertThrows(IllegalArgumentException.class, () -> new McpPoolSettings(0, 0, 5000));
        assertThrows(IllegalArgumentException.class, () -> new McpPoolSettings(2, 3, 5000));
        assertThrows(IllegalArgumentException.class, () -> new McpPoolSettings(2, -1, 5000));
        assertThrows(IllegalArgumentException.class, () -> new McpPoolSettings(2, 0, 249));
        assertThrows(RuntimeException.class, () -> McpPoolSettings.from(
            new MockEnvironment().withProperty("mirel.mcp.db.pool.max", "invalid")));
    }
}
