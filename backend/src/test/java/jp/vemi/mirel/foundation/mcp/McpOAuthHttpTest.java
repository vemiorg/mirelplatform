package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.nimbusds.jose.jwk.RSAKey;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServlet;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;
import jp.vemi.mirel.foundation.abst.dao.entity.UserTenant;
import jp.vemi.mirel.foundation.abst.dao.repository.UserTenantRepository;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

@EnabledIfEnvironmentVariable(named="MCP_TEST_PYTHON", matches=".+")
class McpOAuthHttpTest {
    // Explicitly registered only. The application component scan also includes test configurations.
    static class Login {
        final String password = UUID.randomUUID().toString();
        @Bean UserDetailsService users() {
            return new InMemoryUserDetailsManager(User.withUsername("subject@tenant")
                .password("{noop}" + password).roles("USER").build());
        }
        @Bean SecurityFilterChain login(HttpSecurity http) throws Exception {
            return http.securityMatcher(req -> "/login".equals(req.getServletPath())).authorizeHttpRequests(r -> r.anyRequest().permitAll())
                .formLogin(Customizer.withDefaults()).build();
        }
    }

    private final AtomicReference<String> grantId = new AtomicReference<>();
    private final AnnotationConfigWebApplicationContext web = new AnnotationConfigWebApplicationContext();

    private void install(ServletContext sc, String base) throws Exception {
        web.setServletContext(sc);
        web.getEnvironment().getPropertySources().addFirst(
            new MapPropertySource("loopback", Map.of("test.mcp.base", base)));
        web.register(McpOAuthTest.Config.class, Login.class);
        web.refresh();
        sc.addFilter("security", web.getBean("springSecurityFilterChain", Filter.class))
            .addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), false, "/*");
        sc.addServlet("fallback", new HttpServlet() {}).addMapping("/");
        var metadata = web.getBean(McpResourceMetadata.class);
        sc.addServlet("metadata", metadata).addMapping(metadata.path());
        var profile = web.getBean(McpAuthorization.class);
        var decoder = NimbusJwtDecoder.withPublicKey(web.getBean(RSAKey.class).toRSAPublicKey()).build();
        var repository = mock(UserTenantRepository.class);
        var member = new UserTenant();
        member.setRoleInTenant("MEMBER");
        when(repository.findByUserIdAndTenantId("subject","tenant")).thenReturn(Optional.of(member));
        var verify = new McpTokenVerifier(decoder, base, metadata.resource(), repository, (actor, id) -> {
            if (!profile.active(actor, id)) return false;
            grantId.set(id);
            return true;
        });
        var gateway = new McpGateway(ProMarkerReadTools.catalog(), (a,t) -> true, e -> {});
        sc.addServlet("mcp", new McpServlet(gateway, metadata, Set.of(), verify, (ip, actor) -> 0, () -> {})).addMapping("/mcp");
    }

    @Test void sdkDiscoversAuthorizesAndReadsBeforeRevocation(@TempDir Path dir) throws Exception {
        var server = new Tomcat();
        server.setBaseDir(dir.toString());
        server.setPort(0);
        server.getConnector().setProperty("address", "127.0.0.1");
        var app = server.addContext("", dir.toString());
        try {
            server.init();
            String base = "http://127.0.0.1:" + server.getConnector().getLocalPort();
            app.addServletContainerInitializer((classes, sc) -> {
                try { install(sc, base); }
                catch (Exception e) { throw new ServletException(e); }
            }, Set.of());
            server.start();
            var command = new ProcessBuilder(System.getenv("MCP_TEST_PYTHON"), "-I",
                "../tools/mcp/check_oauth.py", base).inheritIO();
            command.environment().put("MIREL_MCP_TEST_PASSWORD", web.getBean(Login.class).password);
            var process = command.start();
            try {
                assertTrue(process.waitFor(40, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            assertNotNull(grantId.get());
            var grant = web.getBean(OAuth2AuthorizationService.class).findById(grantId.get());
            assertTrue(web.getBean(McpAuthorization.class).revoke(McpOAuthTest.owner("subject@tenant"), grant.getId()));
            var request = HttpRequest.newBuilder(URI.create(base + "/mcp"))
                .header("Authorization", "Bearer " + grant.getAccessToken().getToken().getTokenValue())
                .header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("""
                    {"jsonrpc":"2.0","id":1,"method":"tools/list"}
                    """)).build();
            try (var client = HttpClient.newHttpClient()) {
                assertEquals(401, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
        } finally {
            server.stop();
            web.close();
            server.destroy();
        }
    }
}
