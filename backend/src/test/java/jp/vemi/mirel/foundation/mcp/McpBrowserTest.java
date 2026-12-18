package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import jp.vemi.mirel.foundation.service.EmailService;
import java.net.ServerSocket;
import java.nio.file.*;
import org.junit.jupiter.api.io.TempDir;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import java.util.*;
import java.util.concurrent.TimeUnit;
import jp.vemi.mirel.MiplaApplication;
import jp.vemi.mirel.foundation.abst.dao.entity.*;
import jp.vemi.mirel.foundation.abst.dao.repository.*;
import jp.vemi.mirel.foundation.feature.tenant.dto.TenantStatus;
import jp.vemi.mirel.security.jwt.JwtService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(classes = {MiplaApplication.class, McpOAuthTest.Config.class, McpBrowserTest.Bindings.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1", "spring.main.allow-bean-definition-overriding=true",
    "mipla2.security.api.enabled=false", "spring.sql.init.mode=never"
})
@ActiveProfiles("e2e")
@DirtiesContext
@EnabledIfEnvironmentVariable(named = "MCP_TEST_DATABASE", matches = "disposable")
@EnabledIfEnvironmentVariable(named = "MCP_TEST_NODE", matches = ".+")
class McpBrowserTest {
    private static final String LIMIT_NAMESPACE = UUID.randomUUID().toString();
    // Explicitly registered only. The application component scan also includes test configurations.
    static class Bindings {
        @Bean McpTestSchema schema(JdbcTemplate db) throws Exception { return new McpTestSchema(db); }

        // The servlet handles Bearer verification. Never run the Web JWT or guest fallback for this path.
        @Bean @Order(2)
        SecurityFilterChain resourceChain(HttpSecurity http) throws Exception {
            org.springframework.security.web.util.matcher.RequestMatcher resource =
                req -> (req.getContextPath() + "/mcp").equals(req.getRequestURI());
            return http.securityMatcher(resource).csrf(c -> c.ignoringRequestMatchers(resource))
                .authorizeHttpRequests(r -> r.anyRequest().permitAll()).build();
        }

        @Bean ServletRegistrationBean<McpResourceMetadata> discovery(McpResourceMetadata metadata) {
            return new ServletRegistrationBean<>(metadata, metadata.path());
        }

        @Bean ServletRegistrationBean<McpServlet> tools(McpResourceMetadata metadata, McpAuthorization profile,
                McpSigningKeys signingKeys, McpIdentity identity, AuditLogRepository audit,
                org.springframework.data.redis.core.StringRedisTemplate redis) throws Exception {
            var decoder = signingKeys.decoder();
            var verifier = new McpTokenVerifier(decoder, metadata.issuer(), metadata.resource(),
                identity.memberships(), profile::active);
            var sink = new McpAuditSink(audit);
            var gateway = new McpGateway(ProMarkerReadTools.catalog(), (actor, tool) -> true, sink);
            redis.opsForValue().set("mcp:" + LIMIT_NAMESPACE + ":status", "enabled", java.time.Duration.ofMinutes(5));
            var limiter = new McpRateLimit(redis, LIMIT_NAMESPACE, 60, 30, 15, 10, 60);
            return new ServletRegistrationBean<>(new McpServlet(gateway, metadata, Set.of(), verifier,
                limiter, sink::authenticationFailed), "/mcp");
        }

        @Bean McpIdentity identity(JwtService jwt, SystemUserRepository accounts, UserRepository users,
                                   TenantRepository tenants, UserTenantRepository memberships) {
            return new McpIdentity(jwt, accounts, users, tenants, memberships);
        }
        @Bean McpConnections connections(JdbcTemplate db, TransactionTemplate tx) {
            return new McpConnections(db, tx);
        }
    }

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) throws Exception {
        try (var socket = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            String base = "https://127.0.0.1:" + socket.getLocalPort() + "/mipla2";
            registry.add("test.mcp.base", () -> base);
            registry.add("cors.allowed-origins", () -> base.replace("/mipla2", ""));
        }
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired McpIdentity identity;
    @org.springframework.test.context.bean.override.mockito.MockitoBean(name = "testEmailService")
    EmailService mailbox;
    @Autowired PasswordEncoder passwords;
    @Autowired RegisteredClientRepository clients;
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

    @Test void guestModeBrowser(@TempDir Path tls) throws Exception {
        try {
            clients.save(McpAuthorization.publicClient(McpOAuthTest.CLIENT, McpOAuthTest.REDIRECT));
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
                assertTrue(process.inputReader().lines().anyMatch("MCP_BROWSER_OK"::equals),
                    "Browser did not finish the OTP denial flow");
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } finally {
            db.execute("drop table oauth2_authorization_consent, oauth2_authorization, oauth2_registered_client");
        }
    }
}
