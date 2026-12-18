package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named="MCP_TEST_DATABASE", matches="disposable")
class McpGrantRaceTest {
    @Test void disconnectWinsAgainstAnExchangeThatAlreadyReadTheCode() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("DATABASE_URL"),
            System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASS"));
        var db = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var owner = new McpIdentity.Owner("race", "tenant");
        new McpTestSchema(db);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var clients = new JdbcRegisteredClientRepository(db);
            var client = McpAuthorization.publicClient("race-cli", McpOAuthTest.REDIRECT);
            clients.save(client);
            var grants = new McpJdbcGrants(db, clients, tx);
            var connections = new McpConnections(db, tx);
            var now = Instant.now();
            var code = new OAuth2AuthorizationCode(UUID.randomUUID().toString(), now, now.plusSeconds(60));
            var grant = OAuth2Authorization.withRegisteredClient(client).principalName(owner.name())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).token(code).build();
            grants.save(grant);
            var read = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var exchange = executor.submit(() -> {
                var pending = grants.findById(grant.getId());
                read.countDown();
                assertTrue(resume.await(10, TimeUnit.SECONDS));
                var access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, UUID.randomUUID().toString(),
                    now, now.plusSeconds(300));
                var issued = OAuth2Authorization.from(pending).accessToken(access).build();
                return assertThrows(OAuth2AuthenticationException.class, () -> grants.save(issued)).getError().getErrorCode();
            });
            try {
                assertTrue(read.await(10, TimeUnit.SECONDS));
                assertTrue(connections.disconnect(owner, client.getClientId()));
            } finally {
                resume.countDown();
            }
            assertEquals("invalid_grant", exchange.get(10, TimeUnit.SECONDS));
            assertNull(grants.findById(grant.getId()));
        } finally {
            db.execute("drop table oauth2_authorization_consent, oauth2_authorization, oauth2_registered_client");
        }
    }
}
