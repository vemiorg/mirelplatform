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
            var stored = db.queryForObject("select row_to_json(a)::text from oauth2_authorization a where id = ?",
                String.class, grant.getId());
            assertFalse(stored.contains(code.getTokenValue()));
            var hash = grants.findById(grant.getId()).getToken(OAuth2AuthorizationCode.class).getToken().getTokenValue();
            assertNull(grants.findByToken(hash, new OAuth2TokenType("code")));
            assertNotNull(grants.findByToken(code.getTokenValue(), new OAuth2TokenType("code")));
            assertEquals(0, grants.purgeExpired(10));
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
            for (int i = 0; i < 2; i++) {
                grants.save(OAuth2Authorization.withRegisteredClient(client).principalName(owner.name())
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .attribute("state", "pending-" + i).build());
            }
            var state = new OAuth2TokenType("state");
            assertNotNull(grants.findByToken("pending-0", state));
            db.update("update oauth2_authorization set mcp_created_at = now() - interval '6 minutes'");
            assertNull(grants.findByToken("pending-0", state));
            assertEquals(1, grants.purgeExpired(1));
            assertEquals(1, grants.purgeExpired(100));
            assertEquals(0, grants.purgeExpired(100));
            var expired = new OAuth2AuthorizationCode("expired", now.minusSeconds(60), now.minusSeconds(30));
            grants.save(OAuth2Authorization.withRegisteredClient(client).principalName(owner.name())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).token(expired).build());
            assertEquals(1, grants.purgeExpired(10));
        } finally {
            db.execute("drop table oauth2_authorization_consent, oauth2_authorization, oauth2_registered_client");
        }
    }
}
