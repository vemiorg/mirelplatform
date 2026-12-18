package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static jp.vemi.mirel.foundation.mcp.McpOAuthTest.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.RSAKey;
import java.nio.charset.StandardCharsets;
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
import org.springframework.core.io.ClassPathResource;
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

    @BeforeEach void setup() throws Exception {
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
        for (String file : List.of("client/oauth2-registered-client", "oauth2-authorization", "oauth2-authorization-consent")) {
            var resource = new ClassPathResource(file + "-schema.sql", OAuth2AuthorizationService.class);
            var sql = resource.getContentAsString(StandardCharsets.UTF_8);
            db.execute(sql.substring(sql.indexOf("CREATE TABLE")).replace(" blob ", " text ")
                .replace(" timestamp ", " timestamptz "));
        }
        web.setServletContext(new MockServletContext());
        web.addBeanFactoryPostProcessor(factory -> {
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
        var grants = new JdbcOAuth2AuthorizationService(db, clients);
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
}
