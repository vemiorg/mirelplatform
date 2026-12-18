package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static jp.vemi.mirel.foundation.mcp.McpOAuthTest.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.RSAKey;
import java.util.*;
import jp.vemi.mirel.MiplaApplication;
import jp.vemi.mirel.foundation.abst.dao.entity.*;
import jp.vemi.mirel.foundation.abst.dao.repository.*;
import jp.vemi.mirel.foundation.feature.tenant.dto.TenantStatus;
import jp.vemi.mirel.security.jwt.JwtService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.*;
import org.springframework.security.oauth2.server.authorization.client.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

@SpringBootTest(classes = MiplaApplication.class, properties = {
    "spring.main.allow-bean-definition-overriding=true", "spring.session.jdbc.initialize-schema=never",
    "spring.sql.init.mode=never"
})
@ActiveProfiles("e2e")
@EnabledIfEnvironmentVariable(named = "MCP_TEST_DATABASE", matches = "disposable")
@Transactional
class McpTenantGrantTest {
    @Autowired JwtService login;
    @Autowired SystemUserRepository accounts;
    @Autowired UserRepository users;
    @Autowired TenantRepository tenants;
    @Autowired UserTenantRepository memberships;
    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager manager;
    private final String subject = UUID.randomUUID().toString();
    private final AnnotationConfigWebApplicationContext web = new AnnotationConfigWebApplicationContext();
    private McpIdentity identity;
    private SystemUser account;
    private String token;

    @BeforeEach void setup(TestInfo test) throws Exception {
        identity = new McpIdentity(login, accounts, users, tenants, memberships);
        account = new SystemUser();
        account.setEmail(subject + "@example.invalid");
        account.setPasswordHash("disabled");
        account = accounts.saveAndFlush(account);
        var user = new User();
        user.setUserId(subject);
        user.setSystemUserId(account.getId());
        users.saveAndFlush(user);
        token = login.generateToken(UsernamePasswordAuthenticationToken.authenticated(subject, null, List.of()));
        new McpTestSchema(db);
        web.setServletContext(new MockServletContext());
        web.addBeanFactoryPostProcessor(factory -> {
            if (test.getTags().contains("browser"))
                factory.registerSingleton("connections", new McpConnections(db, new TransactionTemplate(manager)));
            factory.registerSingleton("jdbc", db);
            factory.registerSingleton("identity", identity);
            factory.registerSingleton("tx", new TransactionTemplate(manager));
        });
        web.register(McpOAuthTest.Config.class);
        web.refresh();
        web.getBean(RegisteredClientRepository.class).save(McpAuthorization.publicClient(CLIENT, REDIRECT));
    }

    @AfterEach void close() { web.close(); }

    private Tenant join() {
        var tenant = new Tenant();
        tenant.setTenantId(UUID.randomUUID().toString());
        tenant.setStatus(TenantStatus.ACTIVE);
        tenant = tenants.saveAndFlush(tenant);
        var member = new UserTenant();
        member.setUserId(subject);
        member.setTenantId(tenant.getTenantId());
        member.setRoleInTenant("MEMBER");
        memberships.saveAndFlush(member);
        return tenant;
    }

    private McpOAuthTest flow(String tenant) {
        var flow = new McpOAuthTest();
        flow.oauth = MockMvcBuilders.webAppContextSetup(web).apply(springSecurity()).build();
        flow.principal = authentication(identity.authorize(token, tenant));
        return flow;
    }

    private String issue(String tenant) throws Exception {
        var flow = flow(tenant);
        assertEquals(200, flow.authorize(RESOURCE, CLIENT, REDIRECT, "S256").getStatus());
        var reply = flow.exchange(flow.code(), flow.verifier, RESOURCE);
        assertEquals(200, reply.getStatus());
        return new ObjectMapper().readTree(reply.getContentAsByteArray()).get("access_token").asText();
    }

    @Test void separateConsentsSurviveRepositoryRecreationAndRevokeIndependently() throws Exception {
        var first = join().getTenantId();
        var second = join().getTenantId();
        var a = issue(first);
        var b = issue(second);
        var clients = new JdbcRegisteredClientRepository(db);
        var grants = new McpJdbcGrants(db, clients, new TransactionTemplate(manager));
        var persisted = db.queryForList("select row_to_json(a)::text from oauth2_authorization a", String.class);
        assertTrue(persisted.stream().noneMatch(row -> row.contains(a) || row.contains(b)));
        assertNotNull(grants.findByToken(a, OAuth2TokenType.ACCESS_TOKEN));
        assertNotNull(grants.findByToken(b, null));
        var consents = new JdbcOAuth2AuthorizationConsentService(db, clients);
        var profile = new McpAuthorization(metadata, grants, consents, clients, identity::allowed,
            new TransactionTemplate(manager));
        var decoder = NimbusJwtDecoder.withPublicKey(web.getBean(RSAKey.class).toRSAPublicKey()).build();
        var verifier = new McpTokenVerifier(decoder, ISSUER, RESOURCE, memberships, profile::active);
        assertEquals(first, verifier.apply(a).orElseThrow().tenant());
        assertEquals(second, verifier.apply(b).orElseThrow().tenant());
        var id = decoder.decode(a).getId();
        var client = clients.findByClientId(CLIENT).getId();
        assertNotNull(consents.findById(client, subject + "@" + first));
        assertFalse(profile.revoke(identity.authorize(token, second), id));
        assertTrue(profile.revoke(identity.authorize(token, first), id));
        assertNull(consents.findById(client, subject + "@" + first));
        assertNotNull(consents.findById(client, subject + "@" + second));
        assertTrue(verifier.apply(a).isEmpty());
        assertTrue(verifier.apply(b).isPresent());
        account.setAccountLocked(true);
        accounts.saveAndFlush(account);
        assertTrue(verifier.apply(b).isEmpty());
        assertThrows(AccessDeniedException.class, () -> identity.authorize(token, second));
    }

    @Test void onlyWebLoginAndCurrentMembershipCanDelegate() throws Exception {
        var tenant = join();
        var id = tenant.getTenantId();
        assertThrows(AccessDeniedException.class, () -> identity.authorize(token, "unrelated"));
        assertThrows(AccessDeniedException.class, () -> identity.authorize("invalid", id));
        var cli = login.generateCliToken(subject, SCOPE, CLIENT, List.of());
        assertThrows(AccessDeniedException.class, () -> identity.authorize(cli, id));
        assertNull(identity.authorize(token, id).getCredentials());
        var flow = flow(id);
        var code = flow.code();
        tenant.setStatus(TenantStatus.SUSPENDED);
        tenants.saveAndFlush(tenant);
        assertThrows(AccessDeniedException.class, () -> identity.authorize(token, id));
        assertEquals(400, flow.exchange(code, flow.verifier, RESOURCE).getStatus());
    }
    private final MockHttpSession session = new MockHttpSession();

    private MockHttpServletRequestBuilder submit(String path, MockHttpServletResponse page) throws Exception {
        var form = post(path).session(session).cookie(new Cookie("accessToken", token))
            .contentType("application/x-www-form-urlencoded");
        var fields = java.util.regex.Pattern.compile("type=hidden name=\"([^\"]+)\" value=\"([^\"]*)\"")
            .matcher(page.getContentAsString());
        while (fields.find()) form.param(fields.group(1), org.springframework.web.util.HtmlUtils.htmlUnescape(fields.group(2)));
        return form;
    }

    @Test @Tag("browser") void webConsentAndDisconnect() throws Exception {
        var tenant = join();
        tenant.setTenantName("開発 <script>");
        tenants.saveAndFlush(tenant);
        var id = tenant.getTenantId();
        var other = join().getTenantId();
        var flow = flow(id);
        var cookie = new Cookie("accessToken", token);
        flow.principal = req -> {
            req.setCookies(cookie);
            req.setSession(session);
            return req;
        };
        var mvc = flow.oauth;
        var select = flow.authorize(RESOURCE, CLIENT, REDIRECT, "S256");
        assertEquals(200, select.getStatus());
        assertTrue(select.getContentAsString().contains("開発 &lt;script&gt;"));
        assertTrue(select.getContentAsString().contains(other));
        assertFalse(select.getContentAsString().contains(token));
        String authorize = "/oauth2/authorize";
        mvc.perform(post(authorize).session(session).cookie(cookie).param("tenant", id)
            .param("response_type", "code").param("resource", RESOURCE)).andExpect(status().isForbidden());
        mvc.perform(submit(authorize, select).param("tenant", "unrelated")).andExpect(status().isForbidden());
        for (String wrong : List.of("null", "https://outside.example")) {
            mvc.perform(submit(authorize, select).param("tenant", id).header("Origin", wrong))
                .andExpect(status().isForbidden());
        }
        var location = mvc.perform(submit(authorize, select).param("tenant", id))
            .andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        assertTrue(location.startsWith(ISSUER + "/mcp/consent?"));
        var consent = mvc.perform(get(URI.create(location.replace(CLIENT, "spoofed"))).cookie(cookie).session(session))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertTrue(consent.getContentAsString().contains(CLIENT));
        assertFalse(consent.getContentAsString().contains("spoofed"));
        assertFalse(consent.getContentAsString().contains(other));
        mvc.perform(post(authorize).cookie(cookie).session(session).param("state", "unknown")
            .param("client_id", CLIENT).param("scope", SCOPE)).andExpect(status().isForbidden());
        mvc.perform(submit(authorize, consent).param("scope", SCOPE).with(req -> {
            req.setParameter("tenant", other);
            return req;
        })).andExpect(status().isForbidden());
        var callback = mvc.perform(submit(authorize, consent).param("scope", SCOPE))
            .andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        assertTrue(callback.startsWith(REDIRECT + "?"));
        var params = UriComponentsBuilder.fromUriString(callback).build().getQueryParams();
        assertEquals(flow.state, params.getFirst("state"));
        var reply = flow.exchange(params.getFirst("code"), flow.verifier, RESOURCE);
        assertEquals(200, reply.getStatus());
        var access = new ObjectMapper().readTree(reply.getContentAsByteArray()).get("access_token").asText();
        var decoder = NimbusJwtDecoder.withPublicKey(web.getBean(RSAKey.class).toRSAPublicKey()).build();
        var verifier = new McpTokenVerifier(decoder, ISSUER, RESOURCE, memberships, web.getBean(McpAuthorization.class)::active);
        assertEquals(id, verifier.apply(access).orElseThrow().tenant());
        String path = "/mcp/connections";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        var manage = mvc.perform(get(path).session(session).cookie(cookie)).andExpect(status().isOk())
            .andReturn().getResponse();
        assertTrue(manage.getContentAsString().contains(CLIENT));
        assertFalse(manage.getContentAsString().contains(access));
        assertFalse(manage.getContentAsString().contains(other));
        mvc.perform(post(path).session(session).cookie(cookie).param("tenant", id).param("client_id", CLIENT))
            .andExpect(status().isForbidden());
        assertTrue(verifier.apply(access).isPresent());
        mvc.perform(submit(path, manage).with(req -> {
            req.setParameter("tenant", other);
            return req;
        })).andExpect(status().isNotFound());
        assertTrue(verifier.apply(access).isPresent());
        mvc.perform(submit(path, manage)).andExpect(status().isSeeOther());
        assertTrue(verifier.apply(access).isEmpty());
        assertTrue(mvc.perform(get(path).session(session).cookie(cookie)).andReturn().getResponse()
            .getContentAsString().contains("接続はありません"));
    }

    @Test @Tag("browser") void denyWithoutSavingConsentOrIssuingCode() throws Exception {
        var id = join().getTenantId();
        var flow = flow(id);
        var cookie = new Cookie("accessToken", token);
        flow.principal = req -> {
            req.setCookies(cookie);
            req.setSession(session);
            return req;
        };
        var select = flow.authorize(RESOURCE, CLIENT, REDIRECT, "S256");
        var location = flow.oauth.perform(submit("/oauth2/authorize", select).param("tenant", id))
            .andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        var consent = flow.oauth.perform(get(URI.create(location)).cookie(cookie).session(session))
            .andExpect(status().isOk()).andReturn().getResponse();
        var callback = flow.oauth.perform(submit("/oauth2/authorize", consent))
            .andExpect(status().isFound()).andReturn().getResponse().getRedirectedUrl();
        assertTrue(callback.startsWith(REDIRECT + "?"));
        var params = UriComponentsBuilder.fromUriString(callback).build().getQueryParams();
        assertEquals("access_denied", params.getFirst("error"));
        assertEquals(flow.state, params.getFirst("state"));
        assertFalse(params.containsKey("code"));
        assertTrue(web.getBean(McpConnections.class).clients(new McpIdentity.Owner(subject, id)).isEmpty());
    }
}
