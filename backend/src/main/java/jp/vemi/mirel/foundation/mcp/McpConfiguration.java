package jp.vemi.mirel.foundation.mcp;

import com.nimbusds.jose.jwk.JWKSet;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;
import jp.vemi.mirel.apps.mste.mcp.DraftRegistry;
import jp.vemi.mirel.foundation.abst.dao.repository.*;
import jp.vemi.mirel.security.jwt.JwtService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "mirel.mcp", name = "enabled", havingValue = "true")
class McpConfiguration {
    @Bean McpResourceMetadata mcpMetadata(Environment env) {
        String base = env.getRequiredProperty("mirel.mcp.issuer");
        String context = env.getProperty("server.servlet.context-path", "");
        if (!base.startsWith("https://") || !context.equals(McpResourceMetadata.checked(base).getPath())
                || base.endsWith("/")) throw new IllegalArgumentException("MCP issuer must match HTTPS context");
        return new McpResourceMetadata(base + "/mcp", base, env.getProperty("mirel.mcp.generation", Boolean.class, false));
    }

    @Bean McpSigningKeys mcpKeys(Environment env) {
        var path = Path.of(env.getRequiredProperty("mirel.mcp.jwks"));
        if (!path.isAbsolute() || !Files.isRegularFile(path)) throw new IllegalArgumentException("Missing MCP key file");
        try {
            return new McpSigningKeys(JWKSet.parse(Files.readString(path)));
        } catch (Exception malformed) {
            // Parsing exceptions can contain private material.
            throw new IllegalStateException("Cannot load MCP signing keys");
        }
    }

    @Bean McpDatabase mcpDatabase(Environment env) {
        return new McpDatabase(env.getRequiredProperty("mirel.mcp.db.url"),
            env.getRequiredProperty("mirel.mcp.db.user"), env.getRequiredProperty("mirel.mcp.db.password"));
    }

    @Bean RegisteredClientRepository mcpClients(McpDatabase store, Environment env) {
        String client = env.getRequiredProperty("mirel.mcp.client.id");
        String callback = env.getRequiredProperty("mirel.mcp.client.redirect");
        var builder = RegisteredClient.from(McpAuthorization.publicClient(client, callback));
        if (env.getProperty("mirel.mcp.generation", Boolean.class, false)) builder.scope(McpResourceMetadata.GENERATE);
        var configured = builder.build();
        var jdbc = new JdbcRegisteredClientRepository(store.db);
        // Provision once across nodes. Only the configured client is active on this deployment.
        var registration = store.tx.execute(status -> {
            store.db.queryForList("select pg_advisory_xact_lock(3566)");
            var saved = jdbc.findByClientId(client);
            if (saved == null) {
                jdbc.save(configured);
                return configured;
            }
            if (!saved.getRedirectUris().equals(configured.getRedirectUris()))
                throw new IllegalStateException("Register a new MCP client ID when changing redirect URI");
            return RegisteredClient.from(configured).id(saved.getId()).build();
        });
        return new InMemoryRegisteredClientRepository(Objects.requireNonNull(registration));
    }

    @Bean
    @ConditionalOnProperty(name = {"promarker.authoring.enabled", "promarker.authoring.registration"}, havingValue = "true")
    DraftRegistry draftRegistry(McpDatabase store, McpIdentity identity) {
        return new DraftRegistry(store.db, owner -> identity.allowed(owner)
            && identity.memberships().findByUserIdAndTenantId(owner.subject(), owner.tenant())
                .filter(McpTokenVerifier::member)
                .filter(row -> Set.of("OWNER", "MANAGER").contains(row.getRoleInTenant())).isPresent());
    }

    @Bean
    @ConditionalOnProperty(name={"promarker.authoring.enabled","promarker.authoring.registration",
        "promarker.review.enabled"},havingValue="true")
    jp.vemi.mirel.apps.mste.mcp.WorkingCopies workingCopies(McpDatabase store, DraftRegistry registry,
            jp.vemi.mirel.apps.mste.application.controller.DraftPreviewController worker) {
        return new jp.vemi.mirel.apps.mste.mcp.WorkingCopies(store.db,store.tx,registry,worker::trial);
    }

    @Bean McpJdbcGrants mcpGrants(McpDatabase store, RegisteredClientRepository clients) {
        return new McpJdbcGrants(store.db, clients, store.tx);
    }

    @Bean OAuth2AuthorizationConsentService mcpConsents(McpDatabase store, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationConsentService(store.db, clients);
    }

    @Bean McpIdentity mcpIdentity(JwtService jwt, SystemUserRepository accounts, UserRepository users,
                                   TenantRepository tenants, UserTenantRepository memberships) {
        return new McpIdentity(jwt, accounts, users, tenants, memberships);
    }

    @Bean McpAuthorization mcpAuthorization(McpResourceMetadata metadata, McpJdbcGrants grants,
            OAuth2AuthorizationConsentService consents, RegisteredClientRepository clients,
            McpIdentity identity, McpDatabase store) {
        return new McpAuthorization(metadata, grants, consents, clients, identity::allowed, store.tx);
    }

    @Bean OAuth2TokenCustomizer<JwtEncodingContext> mcpClaims(McpAuthorization profile, McpSigningKeys keys) {
        return context -> {
            context.getJwsHeader().keyId(keys.signingId());
            profile.customize(context);
        };
    }

    @Bean AuthorizationServerSettings mcpIssuer(McpResourceMetadata metadata) {
        return AuthorizationServerSettings.builder().issuer(metadata.issuer()).build();
    }

    @Bean @Order(1)
    SecurityFilterChain mcpIssuerChain(HttpSecurity http, McpAuthorization profile, McpDatabase store,
            McpIdentity identity, McpJdbcGrants grants, RegisteredClientRepository clients,
            McpResourceMetadata metadata) throws Exception {
        var connections = new McpConnections(store.db, store.tx);
        return new McpWeb(identity, connections, grants, clients, metadata).chain(http, profile);
    }

    private static List<String> resourcePaths() {
        var paths = new ArrayList<>(List.of("/mcp"));
        StructuredWeb.OPERATIONS.forEach(op -> paths.add(StructuredWeb.PREFIX + op));
        return paths;
    }

    @Bean @Order(2)
    SecurityFilterChain mcpResourceChain(HttpSecurity http, McpResourceMetadata metadata) throws Exception {
        var routes = new ArrayList<org.springframework.security.web.util.matcher.RequestMatcher>();
        var matcher = PathPatternRequestMatcher.withDefaults();
        resourcePaths().forEach(path -> routes.add(matcher.matcher(path)));
        var resource = new org.springframework.security.web.util.matcher.OrRequestMatcher(routes);
        var discovery = PathPatternRequestMatcher.withDefaults().matcher(org.springframework.http.HttpMethod.GET, metadata.path());
        return http.securityMatcher(new org.springframework.security.web.util.matcher.OrRequestMatcher(resource, discovery))
            .csrf(c -> c.ignoringRequestMatchers(resource))
            .authorizeHttpRequests(r -> r.anyRequest().permitAll()).build();
    }

    @Bean ServletRegistrationBean<McpResourceMetadata> mcpDiscovery(McpResourceMetadata metadata) {
        return new ServletRegistrationBean<>(metadata, metadata.path());
    }

    @Bean ServletRegistrationBean<McpServlet> mcpTools(McpResourceMetadata metadata, McpAuthorization profile,
            McpSigningKeys keys, McpIdentity identity, AuditLogRepository audit, StringRedisTemplate redis,
            Environment env, McpDatabase store) {
        var verifier = new McpTokenVerifier(keys.decoder(), metadata.issuer(), metadata.resource(),
            identity.memberships(), profile::active);
        var sink = new McpAuditSink(audit);
        var stencils = new PublishedStencils(store.db, metadata.scopes().contains(McpResourceMetadata.GENERATE),
            env.getProperty("promarker.authoring.catalog", Boolean.class, false));
        var gateway = new McpGateway(stencils.catalog(), stencils::permitted, sink);
        var limiter = new McpRateLimit(redis, env.getRequiredProperty("mirel.mcp.namespace"),
            env.getProperty("mirel.mcp.limit.peer", Integer.class, 60),
            env.getProperty("mirel.mcp.limit.tenant", Integer.class, 30),
            env.getProperty("mirel.mcp.limit.subject", Integer.class, 15),
            env.getProperty("mirel.mcp.limit.client", Integer.class, 10), 60);
        var origin = java.net.URI.create(metadata.resource());
        var origins = Set.of(origin.getScheme() + "://" + origin.getRawAuthority());
        return new ServletRegistrationBean<>(new McpServlet(gateway, metadata, origins, verifier,
            limiter, sink::authenticationFailed, new StructuredWeb(stencils, gateway)),
            resourcePaths().toArray(String[]::new));
    }

    @Bean(destroyMethod = "shutdown")
    ScheduledExecutorService mcpCleanup(McpJdbcGrants grants, Environment env) {
        int seconds = env.getProperty("mirel.mcp.cleanup.seconds", Integer.class, 60);
        if (seconds < 1 || seconds > 3600) throw new IllegalArgumentException("Invalid MCP cleanup interval");
        var executor = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("mcp-cleanup").factory());
        executor.scheduleWithFixedDelay(() -> {
            try {
                grants.purgeExpired(500);
            } catch (RuntimeException failure) {
                org.slf4j.LoggerFactory.getLogger(McpConfiguration.class).error("MCP grant cleanup failed");
            }
        }, seconds, seconds, TimeUnit.SECONDS);
        return executor;
    }
}
