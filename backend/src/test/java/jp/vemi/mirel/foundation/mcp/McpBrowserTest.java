package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import jp.vemi.mirel.foundation.service.EmailService;
import java.net.ServerSocket;
import java.nio.file.*;
import org.junit.jupiter.api.io.TempDir;
import java.util.*;
import java.util.concurrent.TimeUnit;
import jp.vemi.mirel.MiplaApplication;
import jp.vemi.mirel.foundation.abst.dao.entity.*;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;
import jp.vemi.mirel.foundation.feature.tenant.dto.TenantStatus;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;

@SpringBootTest(classes = MiplaApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "mirel.mcp.enabled=true", "mirel.mcp.generation=true", "mirel.mcp.limit.client=55",
    "mirel.mcp.limit.subject=55", "mirel.mcp.limit.tenant=55", "server.address=127.0.0.1", "spring.main.allow-bean-definition-overriding=true",
    "mipla2.security.api.enabled=${MCP_TEST_API_ENABLED:true}", "mirel.mcp.cleanup.seconds=1", "spring.sql.init.mode=never"
})
@ActiveProfiles("e2e")
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "MCP_TEST_DATABASE", matches = "disposable")
@EnabledIfEnvironmentVariable(named = "MCP_TEST_NODE", matches = ".+")
class McpBrowserTest {
    private static final String LIMIT_NAMESPACE = UUID.randomUUID().toString();
    @TempDir static Path storage;
    @Autowired McpDatabase store;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate limits;

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) throws Exception {
        try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            String base = "https://127.0.0.1:" + socket.getLocalPort() + "/mipla2";
            String url = System.getenv("DATABASE_URL");
            String user = System.getenv("DATABASE_USER");
            String password = System.getenv("DATABASE_PASS");
            try (var connection = java.sql.DriverManager.getConnection(url, user, password)) {
                connection.setAutoCommit(false);
                for (String script : List.of("bootstrap.sql", "postgresql.sql", "generation.sql")) {
                    org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,
                        new org.springframework.core.io.ClassPathResource("mcp/" + script));
                }
                connection.commit();
            }
            var key = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).keyID("browser").generate();
            var file = Files.writeString(storage.resolve("keys.json"), new com.nimbusds.jose.jwk.JWKSet(key).toString(false));
            registry.add("mirel.mcp.issuer", () -> base);
            registry.add("mirel.mcp.db.url", () -> url);
            registry.add("mirel.mcp.db.user", () -> user);
            registry.add("mirel.mcp.db.password", () -> password);
            registry.add("mirel.mcp.jwks", file::toString);
            registry.add("mirel.mcp.namespace", () -> LIMIT_NAMESPACE);
            registry.add("mirel.mcp.client.id", () -> McpOAuthTest.CLIENT);
            registry.add("mirel.mcp.client.redirect", () -> McpOAuthTest.REDIRECT);
            registry.add("mirel.promarker.stencil.user", storage::toString);
            registry.add("cors.allowed-origins", () -> base.replace("/mipla2", ""));
        }
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired McpIdentity identity;
    @org.springframework.test.context.bean.override.mockito.MockitoBean(name = "testEmailService")
    EmailService mailbox;
    @Autowired PasswordEncoder passwords;
    @Autowired McpResourceMetadata metadata;

    @Test void limitsAreSharedAndTenantScoped(@Autowired org.springframework.data.redis.core.StringRedisTemplate redis) {
        String ns = UUID.randomUUID().toString();
        var a = new McpRateLimit(redis, ns, 1, 4, 2, 1, 60);
        var b = new McpRateLimit(redis, ns, 1, 4, 2, 1, 60);
        var user = new McpGateway.Actor("one", "t1", "client", Set.of());
        var status = "mcp:" + ns + ":status";
        assertThrows(IllegalStateException.class, () -> a.retryAfter("127.0.0.1", null));
        redis.opsForValue().set(status, "enabled", java.time.Duration.ofMinutes(1));
        assertEquals(0, a.retryAfter("127.0.0.1", null));
        assertTrue(b.retryAfter("127.0.0.1", null) > 0);
        redis.delete(status);
        assertThrows(IllegalStateException.class, () -> b.retryAfter("127.0.0.2", null));
        assertEquals(0, a.retryAfter("127.0.0.1", user));
        assertTrue(b.retryAfter("127.0.0.2", new McpGateway.Actor("two","t1","client",Set.of())) > 0);
        assertEquals(0, b.retryAfter("127.0.0.2", new McpGateway.Actor("one","t1","other",Set.of())));
        assertTrue(a.retryAfter("127.0.0.2", new McpGateway.Actor("one","t1","third",Set.of())) > 0);
        assertTrue(a.retryAfter("127.0.0.2", new McpGateway.Actor("three","t1","fresh",Set.of())) > 0);
        assertEquals(0, b.retryAfter("127.0.0.2", new McpGateway.Actor("one","t2","client",Set.of())));
    }

    @Test void stableClientRegistrationAndCleanup(@Autowired org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository clients)
            throws Exception {
        var config = new McpConfiguration();
        var env = new org.springframework.mock.env.MockEnvironment()
            .withProperty("mirel.mcp.client.id", McpOAuthTest.CLIENT)
            .withProperty("mirel.mcp.client.redirect", McpOAuthTest.REDIRECT);
        var client = clients.findByClientId(McpOAuthTest.CLIENT);
        assertEquals(client.getId(), config.mcpClients(store, env).findByClientId(McpOAuthTest.CLIENT).getId());
        env.setProperty("mirel.mcp.client.redirect", "https://example.org/different");
        assertThrows(IllegalStateException.class, () -> config.mcpClients(store, env));
        store.db.update("""
            insert into oauth2_authorization(id, registered_client_id, principal_name, authorization_grant_type, mcp_created_at)
            values ('stale', ?, 'stale@org', 'authorization_code', now() - interval '6 minutes'),
                   ('fresh', ?, 'fresh@org', 'authorization_code', now())
            """, client.getId(), client.getId());
        for (int i = 0; i < 20; i++) {
            if (store.db.queryForList("select id from oauth2_authorization where id='stale'").isEmpty()) break;
            Thread.sleep(200);
        }
        assertEquals(List.of("fresh"), store.db.queryForList(
            "select id from oauth2_authorization where id in ('stale','fresh')", String.class));
    }

    @Test void publicationIsCheckedOnEachCall() throws Exception {
        var dir = Files.createDirectories(storage.resolve("stencil/user/live/restricted/261218B"));
        var settings = Files.writeString(dir.resolve("stencil-settings.yml"), """
            stencil:
              config: {id: /live/restricted, name: Restricted, serial: 261218B}
              dataElement: [{id: field}]
              dataDomain: [{id: field, name: Title, type: text}]
            """);
        var hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(Files.readAllBytes(settings)));
        store.db.update("insert into mcp_publication values ('org', 'owner', ?, '/live/restricted','261218B','Restricted',?)",
            McpOAuthTest.CLIENT, hash);
        var published = new PublishedStencils(store.db);
        var gateway = new McpGateway(published.catalog(), published::permitted, ignored -> {});
        var scope = Set.of(McpResourceMetadata.READ);
        var owner = new McpGateway.Actor("owner", "org", McpOAuthTest.CLIENT, scope);
        var args = Map.of("id", "/live/restricted", "serial", "261218B");
        assertEquals(3, gateway.list(owner).size());
        var enabled = new PublishedStencils(store.db, true);
        var live = new McpGateway(enabled.catalog(), enabled::permitted, ignored -> {});
        var generator = new McpGateway.Actor("owner", "org", McpOAuthTest.CLIENT, Set.of(McpResourceMetadata.GENERATE));
        var request = Map.of("id", args.get("id"), "serial", args.get("serial"), "inputs", Map.of("field","world"));
        assertThrows(McpGateway.Rejected.class, () -> live.call(generator, "promarker_generate", request));
        var template = Files.writeString(dir.resolve("hello.ftl"), "hello ${field}");
        store.db.update("update mcp_publication set revision_sha256=? where tenant_id='org'", digest(settings, template));
        assertThrows(McpGateway.Rejected.class, () -> live.call(owner, "promarker_generate", request));
        assertThrows(McpGateway.Rejected.class, () -> live.call(generator, "promarker_generate", args));
        assertNotNull(live.call(generator, "promarker_generate", request).get("archiveBase64"));
        Files.writeString(template, "modified");
        assertThrows(McpGateway.Rejected.class, () -> live.call(generator, "promarker_generate", request));
        assertEquals("/live/restricted", gateway.call(owner, "promarker_describe", args).get("id"));
        for (var other : List.of(new McpGateway.Actor("owner", "other", McpOAuthTest.CLIENT, scope),
                new McpGateway.Actor("other", "org", McpOAuthTest.CLIENT, scope),
                new McpGateway.Actor("owner", "org", "other", scope))) {
            assertTrue(gateway.list(other).isEmpty());
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(other, "promarker_describe", args));
        }
        Files.writeString(settings, "# changed", StandardOpenOption.APPEND);
        assertEquals(List.of(), gateway.call(owner, "promarker_search", Map.of()).get("stencils"));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(owner, "promarker_describe", args));
        store.db.update("delete from mcp_publication where tenant_id='org'");
        assertTrue(gateway.list(owner).isEmpty());
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(owner, "promarker_search", Map.of()));
    }

    private String digest(Path settings, Path template) throws Exception {
        var manifest = new java.util.TreeMap<String,String>();
        for (var path : List.of(settings, template))
            manifest.put(path.getFileName().toString(), HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(manifest)
            .replace("\":\"", "\": \"").replace("\",\"", "\", \"");
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test void authorizedBrowser(@TempDir Path tls) throws Exception {
        try {
            limits.opsForValue().set("mcp:" + LIMIT_NAMESPACE + ":status", "enabled", java.time.Duration.ofMinutes(5));
            String id = UUID.randomUUID().toString();
            String password = UUID.randomUUID().toString();
            var account = new SystemUser();
            account.setUsername(id);
            account.setEmail(id + "@example.invalid");
            account.setEmailVerified(true);
            account.setPasswordHash(passwords.encode(password));
            account = identity.accounts().saveAndFlush(account);
            var tenant = new Tenant();
            tenant.setTenantId(id);
            tenant.setTenantName("Browser test");
            tenant.setStatus(TenantStatus.ACTIVE);
            identity.tenants().saveAndFlush(tenant);
            var user = new User();
            user.setUserId(id);
            user.setUsername(id);
            user.setEmail(account.getEmail());
            user.setTenantId(id);
            user.setSystemUserId(account.getId());
            user.setRoles("USER");
            identity.users().saveAndFlush(user);
            var member = new UserTenant();
            member.setUserId(id);
            member.setTenantId(id);
            member.setRoleInTenant("MEMBER");
            identity.memberships().saveAndFlush(member);
            var revision = Files.createDirectories(storage.resolve("stencil/user/live/boundary/261218A"));
            var settings = Files.writeString(revision.resolve("stencil-settings.yml"), """
                stencil:
                  config: {id: /live/boundary, name: Live Boundary, serial: 261218A}
                  dataElement: [{id: field}]
                  dataDomain: [{id: field, name: Title, type: text, value: private-default}]
                """);
            var hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(settings)));
            store.db.update("insert into mcp_publication values (?, ?, ?, '/live/boundary','261218A','Live Boundary',?)",
                id, id, McpOAuthTest.CLIENT, hash);
            var template = Files.writeString(revision.resolve("hello.txt.ftl"), "Hello ${field}!");
            store.db.update("update mcp_publication set revision_sha256=? where tenant_id=?", digest(settings, template), id);
            // Only this disposable OAuth subject can use the pinned repository profile.
            var sample = new org.springframework.core.io.ClassPathResource(
                "promarker/stencil/samples/samples/python-boundary/261218A/stencil-settings.yml");
            var sampleHash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(sample.getContentAsByteArray()));
            store.db.update("""
                insert into mcp_publication values (?, ?, ?, '/samples/python-boundary', '261218A',
                  'Python Domain Boundary', ?, ?)
                """, id, id, McpOAuthTest.CLIENT, sampleHash,
                "db996e7aabdfd0efb1a535a6dddce7411fa2bb252f74639bb32cef43c496d266");
            var config = Files.writeString(tls.resolve("openssl.cnf"), """
                [req]
                distinguished_name=dn
                prompt=no
                x509_extensions=ext
                [dn]
                CN=127.0.0.1
                [ext]
                subjectAltName=IP:127.0.0.1
                """);
            var cert = tls.resolve("cert.pem");
            var key = tls.resolve("key.pem");
            var openssl = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                "-days", "1", "-config", config.toString(), "-keyout", key.toString(), "-out", cert.toString())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            assertEquals(0, openssl.waitFor());
            var command = new ProcessBuilder(System.getenv("MCP_TEST_NODE"), "../tools/mcp/check_browser.cjs",
                metadata.issuer(), Integer.toString(port), id)
                .redirectError(ProcessBuilder.Redirect.INHERIT);
            command.environment().put("MCP_BROWSER_PASSWORD", password);
            command.environment().put("MCP_TEST_SOURCE", revision.toString());
            command.environment().put("NODE_EXTRA_CA_CERTS", cert.toString());
            command.environment().put("MCP_TLS_KEY", key.toString());
            var delivery = new java.util.concurrent.CompletableFuture<String>();
            doAnswer(invocation -> {
                Map<String,Object> fields = invocation.getArgument(3);
                delivery.complete((String) fields.get("otpCode"));
                return null;
            }).when(mailbox).sendTemplateEmail(eq(account.getEmail()), anyString(), eq("otp-login"), anyMap());
            var process = command.start();
            try {
                var completed = java.util.concurrent.CompletableFuture.anyOf(process.onExit(), delivery);
                if (completed.get(100, TimeUnit.SECONDS) instanceof String otp) {
                    // Vite treats EOF on stdin as a shutdown request. Keep the pipe open.
                    var input = process.outputWriter();
                    input.write(otp + "\n");
                    input.flush();
                }
                assertTrue(process.waitFor(50, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
                assertTrue(delivery.isDone());
                assertTrue(db.queryForObject("""
                    select count(*) from mir_audit_log where event_type = 'MCP_AUTH_FAILED'
                    and user_id is null and tenant_id is null and metadata is null
                    """, Integer.class) >= 2);
                var markers = process.inputReader().lines().toList();
                if (System.getenv("MCP_TEST_PYTHON") != null) assertTrue(markers.contains("MCP_GENERATION_OK"));
                assertTrue(markers.contains("MCP_BROWSER_OK"),
                    "Browser did not finish the OTP denial flow");
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } finally {
            limits.delete("mcp:" + LIMIT_NAMESPACE + ":status");
        }
    }
}
