package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class McpConfigurationTest {
    @Test void noRegistrationByDefault() {
        new ApplicationContextRunner().withUserConfiguration(McpConfiguration.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(McpResourceMetadata.class).isEmpty());
            assertTrue(context.getBeansOfType(McpDatabase.class).isEmpty());
            assertTrue(context.getBeansOfType(McpSigningKeys.class).isEmpty());
        });
    }

    @Test void requireCanonicalHttpsIssuer() {
        var config = new McpConfiguration();
        var env = new MockEnvironment().withProperty("server.servlet.context-path", "/mipla2");
        for (String issuer : java.util.List.of("http://127.0.0.1/mipla2", "https://example.org/other",
                "https://example.org/mipla2?bad")) {
            env.setProperty("mirel.mcp.issuer", issuer);
            assertThrows(IllegalArgumentException.class, () -> config.mcpMetadata(env));
        }
    }

    @Test void noFallbackOnMissingOrInvalidKey(@TempDir Path temp) throws Exception {
        var config = new McpConfiguration();
        var key = temp.resolve("mcp.json");
        var env = new MockEnvironment().withProperty("mirel.mcp.jwks", key.toString());
        assertThrows(IllegalArgumentException.class, () -> config.mcpKeys(env));
        Files.writeString(key, "invalid-key-material");
        var failure = assertThrows(IllegalStateException.class, () -> config.mcpKeys(env));
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("invalid-key-material"));
    }
}
