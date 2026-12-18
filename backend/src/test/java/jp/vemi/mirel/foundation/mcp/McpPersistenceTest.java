package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import jakarta.persistence.EntityManager;
import jp.vemi.mirel.MiplaApplication;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;
import jp.vemi.mirel.foundation.abst.dao.entity.UserTenant;
import jp.vemi.mirel.foundation.abst.dao.repository.AuditLogRepository;
import jp.vemi.mirel.foundation.abst.dao.repository.UserTenantRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(classes = MiplaApplication.class, properties = {
    "spring.main.allow-bean-definition-overriding=true", "spring.session.jdbc.initialize-schema=never",
    "spring.sql.init.mode=never"
})
@ActiveProfiles("e2e")
@EnabledIfEnvironmentVariable(named = "MCP_TEST_DATABASE", matches = "disposable")
@Transactional
class McpPersistenceTest {
    @Autowired UserTenantRepository memberships;
    @Autowired AuditLogRepository audit;
    @Autowired EntityManager entityManager;

    @Test void membershipAndAuditRoundTrip() throws Exception {
        var issuer = new TestIssuer();
        var verifier = issuer.verifierFor(memberships);
        String tenant = UUID.randomUUID().toString();
        String token = issuer.issue(c -> c.claim("tenant_id", tenant));
        assertTrue(verifier.apply(token).isEmpty());
        var membership = new UserTenant();
        membership.setUserId("subject");
        membership.setTenantId(tenant);
        membership.setRoleInTenant("MEMBER");
        membership = memberships.saveAndFlush(membership);
        entityManager.clear();
        var actor = verifier.apply(token).orElseThrow();
        var gateway = new McpGateway(ProMarkerReadTools.catalog(), (a, t) -> true, new McpAuditSink(audit));
        gateway.call(actor, "promarker_search", Map.of("query", "PRIVATE_SEARCH"));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(actor, "PRIVATE_TOOL", Map.of()));
        entityManager.clear();
        var rows = audit.findByTenantId(tenant, PageRequest.of(0, 10)).getContent();
        assertEquals(4, rows.size());
        assertEquals(2, rows.stream().filter(row -> row.getMetadata().contains("started")).count());
        assertTrue(rows.stream().allMatch(row -> row.getUserId().equals("subject")
            && !row.getMetadata().contains("PRIVATE") && !row.getResourceId().contains("PRIVATE")));
        assertTrue(rows.stream().anyMatch(row -> row.getMetadata().contains("denied")));
        assertTrue(rows.stream().anyMatch(row -> row.getMetadata().contains("success")));
        membership.setLeftAt(Instant.now());
        memberships.saveAndFlush(membership);
        entityManager.clear();
        assertTrue(verifier.apply(token).isEmpty());
    }
}
