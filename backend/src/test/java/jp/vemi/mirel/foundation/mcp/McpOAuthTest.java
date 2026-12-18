package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.security.MessageDigest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;
import java.util.*;
import java.util.regex.Pattern;
import jp.vemi.mirel.foundation.abst.dao.entity.UserTenant;
import jp.vemi.mirel.foundation.abst.dao.repository.UserTenantRepository;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;

@SpringJUnitWebConfig(McpOAuthTest.Config.class)
class McpOAuthTest {
    static final String REDIRECT = "http://127.0.0.1:8765/callback";
    static final String CLIENT = "mirel-cli";
    static final String RESOURCE = "https://mirel.example/mcp";
    static final String ISSUER = "https://login.example";
    static final String SCOPE = "promarker:read";
    static final McpResourceMetadata metadata = new McpResourceMetadata(RESOURCE, ISSUER);

    // Explicitly registered only. The application component scan also includes test configurations.
    @EnableWebSecurity
    static class Config {
        @Bean McpResourceMetadata resource(org.springframework.core.env.Environment env) {
            String base = env.getProperty("test.mcp.base");
            return base == null ? metadata : new McpResourceMetadata(base + "/mcp", base);
        }
        @Bean RSAKey signingKey() throws Exception { return new RSAKeyGenerator(2048).keyID("test").generate(); }
        @Bean McpSigningKeys keys(RSAKey key) { return new McpSigningKeys(new JWKSet(key)); }
        @Bean RegisteredClientRepository clients(ObjectProvider<JdbcOperations> db, ObjectProvider<McpTestSchema> schema) {
            schema.getIfAvailable();
            if (db.getIfAvailable() == null)
                return new InMemoryRegisteredClientRepository(McpAuthorization.publicClient(CLIENT, REDIRECT));
            return new JdbcRegisteredClientRepository(db.getObject());
        }
        @Bean OAuth2AuthorizationService grants(ObjectProvider<JdbcOperations> db, RegisteredClientRepository clients,
                ObjectProvider<TransactionOperations> tx) {
            return db.getIfAvailable() == null ? new InMemoryOAuth2AuthorizationService()
                : new McpJdbcGrants(db.getObject(), clients, tx.getObject());
        }
        @Bean OAuth2AuthorizationConsentService consents(ObjectProvider<JdbcOperations> db, RegisteredClientRepository clients) {
            return db.getIfAvailable() == null ? new InMemoryOAuth2AuthorizationConsentService()
                : new JdbcOAuth2AuthorizationConsentService(db.getObject(), clients);
        }
        @Bean McpAuthorization profile(OAuth2AuthorizationService grants, OAuth2AuthorizationConsentService consents,
                                       RegisteredClientRepository clients, McpResourceMetadata metadata,
                                       ObjectProvider<McpIdentity> identity, ObjectProvider<TransactionOperations> tx) {
            return new McpAuthorization(metadata, grants, consents, clients,
                identity.getIfAvailable() == null ? owner -> owner.name().equals("subject@tenant") : identity.getObject()::allowed,
                tx.getIfAvailable(TransactionOperations::withoutTransaction));

        }
        @Bean OAuth2TokenCustomizer<JwtEncodingContext> claims(McpAuthorization profile, McpSigningKeys keys) {
            return context -> {
                context.getJwsHeader().keyId(keys.signingId());
                profile.customize(context);
            };
        }
        @Bean AuthorizationServerSettings settings(McpResourceMetadata metadata) {
            return AuthorizationServerSettings.builder().issuer(metadata.issuer()).build();
        }
        @org.springframework.core.annotation.Order(1)
        @Bean SecurityFilterChain as(HttpSecurity http, McpAuthorization profile, ObjectProvider<McpConnections> connections,
                               ObjectProvider<McpIdentity> identity, OAuth2AuthorizationService grants,
                               RegisteredClientRepository clients, McpResourceMetadata metadata) throws Exception {
            if (connections.getIfAvailable() != null)
                return new McpWeb(identity.getObject(), connections.getObject(), grants, clients, metadata).chain(http, profile);
            var as = OAuth2AuthorizationServerConfigurer.authorizationServer();
            return http.securityMatcher(as.getEndpointsMatcher()).with(as, c -> {})
                .addFilterBefore(profile.resourceGuard(), org.springframework.security.web.csrf.CsrfFilter.class)
                .authorizeHttpRequests(r -> r.anyRequest().authenticated()).build();
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired McpAuthorization profile;
    @Autowired RSAKey key;
    @Autowired McpSigningKeys keys;
    MockMvc oauth;
    org.springframework.test.web.servlet.request.RequestPostProcessor principal = user("subject@tenant");
    final String verifier = UUID.randomUUID().toString() + UUID.randomUUID();
    final String state = UUID.randomUUID().toString();

    @BeforeEach void setup() {
        var consents = context.getBean(OAuth2AuthorizationConsentService.class);
        var client = context.getBean(RegisteredClientRepository.class).findByClientId(CLIENT);
        var remembered = consents.findById(client.getId(), "subject@tenant");
        if (remembered != null) consents.remove(remembered);
        oauth = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    MockHttpServletResponse authorize(String resource, String client, String redirect, String method) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        return oauth.perform(get("/oauth2/authorize").with(principal)
            .queryParam("response_type","code").queryParam("client_id",client).queryParam("redirect_uri",redirect)
            .queryParam("scope",SCOPE).queryParam("state",state).queryParam("resource",resource)
            .queryParam("code_challenge",Base64.getUrlEncoder().withoutPadding().encodeToString(hash))
            .queryParam("code_challenge_method",method)).andReturn().getResponse();
    }

    String code() throws Exception {
        var page = authorize(RESOURCE, CLIENT, REDIRECT, "S256");
        String location = page.getRedirectedUrl();
        if (location == null) {
            var field = Pattern.compile("name=\"state\" value=\"([^\"]+)\"").matcher(page.getContentAsString());
            assertTrue(field.find(), "expected consent page");
            location = oauth.perform(post("/oauth2/authorize").with(principal)
                .contentType("application/x-www-form-urlencoded")
                .param("client_id",CLIENT).param("state",field.group(1)).param("scope",SCOPE))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        }
        assertNotNull(location);
        assertTrue(location.startsWith(REDIRECT + "?"));
        var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertEquals(state, params.getFirst("state"));
        return Objects.requireNonNull(params.getFirst("code"));
    }

    MockHttpServletResponse exchange(String code, String proof, String resource) throws Exception {
        return oauth.perform(post("/oauth2/token").contentType("application/x-www-form-urlencoded")
            .param("client_id",CLIENT).param("grant_type","authorization_code").param("redirect_uri",REDIRECT)
            .param("code",code).param("code_verifier",proof).param("resource",resource)).andReturn().getResponse();
    }

    @Test void resourceMustAppearExactlyOnce() throws Exception {
        for (var path : List.of("/oauth2/authorize", "/oauth2/token")) {
            oauth.perform(post(path).param("response_type", "code"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_target"));
            oauth.perform(post(path).param("response_type", "code").param("resource", RESOURCE, RESOURCE))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("invalid_target"));
        }
    }

    @Test void decliningConsentDoesNotReturnACode() throws Exception {
        var page = authorize(RESOURCE, CLIENT, REDIRECT, "S256");
        var field = Pattern.compile("name=\"state\" value=\"([^\"]+)\"").matcher(page.getContentAsString());
        assertTrue(field.find());
        var location = oauth.perform(post("/oauth2/authorize").with(principal)
            .contentType("application/x-www-form-urlencoded")
            .param("client_id",CLIENT).param("state",field.group(1)))
            .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        var params = UriComponentsBuilder.fromUriString(location).build().getQueryParams();
        assertEquals("access_denied", params.getFirst("error"));
        assertFalse(params.containsKey("code"));
    }

    @Test void onlyRegisteredClientRedirectAndResource() throws Exception {
        assertEquals(400, authorize("https://other.example/mcp",CLIENT,REDIRECT,"S256").getStatus());
        assertEquals(400, authorize(RESOURCE,"unknown",REDIRECT,"S256").getStatus());
        assertEquals(400, authorize(RESOURCE,CLIENT,"https://other.example/cb","S256").getStatus());
        assertTrue(authorize(RESOURCE,CLIENT,REDIRECT,"plain").getRedirectedUrl().contains("error="));
        assertThrows(IllegalArgumentException.class, () -> McpAuthorization.publicClient("unsafe","http://other.example/cb"));
    }

    @Test void wrongResourceWrongProofAndCodeReplayFail() throws Exception {
        var first = code();
        assertEquals(400, exchange(first,verifier,"https://other.example/mcp").getStatus());
        assertNotEquals(200, exchange(first,"x".repeat(64),RESOURCE).getStatus());
        var second = code();
        assertEquals(200, exchange(second,verifier,RESOURCE).getStatus());
        assertNotEquals(200, exchange(second,verifier,RESOURCE).getStatus());
    }

    static org.springframework.security.core.Authentication owner(String name) {
        return org.springframework.security.authentication.UsernamePasswordAuthenticationToken
            .authenticated(name, null, List.of());
    }

    private String access() throws Exception {
        var reply = exchange(code(), verifier, RESOURCE);
        assertEquals(200, reply.getStatus());
        return new ObjectMapper().readTree(reply.getContentAsByteArray()).get("access_token").asText();
    }

    @Test void overlapAndRetireIssuerKeys() throws Exception {
        var decoder = keys.decoder();
        var first = access();
        var next = new RSAKeyGenerator(2048).keyID("next").generate();
        try {
            assertThrows(IllegalArgumentException.class, () -> keys.replace(new JWKSet(List.of(key, next))));
            assertThrows(IllegalArgumentException.class, () -> keys.replace(new JWKSet(next.toPublicJWK())));
            assertThrows(IllegalArgumentException.class, () -> keys.replace(
                new JWKSet(new RSAKey.Builder(next).keyID("test").build())));
            assertEquals("test", decoder.decode(first).getHeaders().get("kid"));
            keys.replace(new JWKSet(List.of(next, key.toPublicJWK())));
            var second = access();
            assertEquals("next", decoder.decode(second).getHeaders().get("kid"));
            assertEquals("test", decoder.decode(first).getHeaders().get("kid"));
            var jwks = oauth.perform(get("/oauth2/jwks")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
            var published = JWKSet.parse(jwks);
            assertEquals(2, published.size());
            assertTrue(published.getKeys().stream().noneMatch(JWK::isPrivate));
            keys.replace(new JWKSet(next));
            assertThrows(JwtException.class, () -> decoder.decode(first));
            assertEquals("next", decoder.decode(second).getHeaders().get("kid"));
        } finally {
            keys.replace(new JWKSet(key));
        }
    }

    @Test void discoverGrantAccessAndRevoke() throws Exception {
        oauth.perform(get("/.well-known/oauth-authorization-server"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.issuer").value(ISSUER))
            .andExpect(jsonPath("$.token_endpoint").value(ISSUER + "/oauth2/token"));
        var reply = exchange(code(), verifier, RESOURCE);
        assertEquals(200, reply.getStatus());
        var json = new ObjectMapper().readTree(reply.getContentAsByteArray());
        assertFalse(json.has("refresh_token"));
        String token = json.get("access_token").asText();
        var decoder = keys.decoder();
        var jwt = decoder.decode(token);
        var repository = mock(UserTenantRepository.class);
        var member = new UserTenant();
        member.setRoleInTenant("MEMBER");
        when(repository.findByUserIdAndTenantId("subject","tenant")).thenReturn(Optional.of(member));
        var verify = new McpTokenVerifier(decoder, ISSUER, RESOURCE, repository, profile::active);
        var servlet = new McpServlet(new McpGateway(ProMarkerReadTools.catalog(), (a,t) -> true, e -> {}),
            metadata, Set.of(), verify, (ip, actor) -> 0, () -> {});
        assertFalse(profile.revoke(owner("other@tenant"),jwt.getId()));
        assertFalse(profile.revoke(owner("subject@other"),jwt.getId()));
        assertEquals(200, list(servlet, token));
        assertTrue(profile.revoke(owner("subject@tenant"),jwt.getId()));
        assertEquals(401, list(servlet, token));
        assertFalse(profile.revoke(owner("subject@tenant"),jwt.getId()));
    }

    private int list(McpServlet servlet, String token) throws Exception {
        var req = new MockHttpServletRequest("POST","/mcp");
        req.setContentType("application/json");
        req.addHeader("Authorization","Bearer " + token);
        req.addHeader("Accept","application/json, text/event-stream");
        req.setContent("""
            {"jsonrpc":"2.0","id":1,"method":"tools/list"}
            """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var res = new MockHttpServletResponse();
        servlet.service(req, res);
        if (res.getStatus() == 200) assertTrue(res.getContentAsString().contains("promarker_search"));
        return res.getStatus();
    }
}
