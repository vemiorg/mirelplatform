package jp.vemi.mirel.apps.mste.mcp;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import jp.vemi.mirel.foundation.abst.dao.entity.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity;
import jp.vemi.mirel.foundation.workflow.WorkflowOperation.Execution;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;

import java.util.*;

class ProMarkerWorkflowTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "MCP_TEST_DATABASE", matches = "disposable")
    void onlyDeliveryLoginCanApplyApprovedVersionAndLookUpReceipt() throws Exception {
        String url = System.getenv("DATABASE_URL");
        var db =
                new JdbcTemplate(
                        new DriverManagerDataSource(
                                url,
                                System.getenv("DATABASE_USER"),
                                System.getenv("DATABASE_PASS")));
        String schema = "wf_" + UUID.randomUUID().toString().replace("-", "");
        String delivery = schema + "_job", web = schema + "_web";
        String secret = UUID.randomUUID().toString();
        try {
            for (String login : List.of(delivery, web))
                db.execute("create role " + login + " login password '" + secret + "'");
            db.execute("create schema " + schema);
            db.execute(
                    "create table "
                            + schema
                            + ".oauth2_registered_client(client_id varchar(100) primary key)");
            db.execute(
                    "create table "
                            + schema
                            + ".mcp_publication(tenant_id varchar,subject_id varchar,client_id"
                            + " varchar,stencil_id varchar,serial varchar,stencil_name"
                            + " varchar,settings_sha256 varchar,revision_sha256 varchar)");
            for (String file :
                    List.of(
                            "drafts",
                            "catalog",
                            "web-review",
                            "versions",
                            "audience",
                            "workflow")) {
                var sql =
                        new org.springframework.core.io.ClassPathResource("mcp/" + file + ".sql")
                                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                db.execute(sql.replace("mirel_mcp", schema));
            }
            db.execute("grant usage on schema " + schema + " to " + web + "," + delivery);
            for (String fn : List.of("workflow_publish", "workflow_result", "workflow_policy"))
                db.execute("grant execute on function " + schema + "." + fn + " to " + delivery);
            db.execute(
                    "grant select on "
                            + schema
                            + ".promarker_destinations,"
                            + schema
                            + ".promarker_queue,"
                            + schema
                            + ".promarker_review_log to "
                            + web);
            db.execute("grant execute on function " + schema + ".promarker_review to " + web);
            db.update(
                    "insert into "
                            + schema
                            + ".promarker_reviewer values ('t','web',?,'bob',true,true,false)",
                    web);
            db.execute("insert into " + schema + ".workflow_policy_admin values ('t','bob')");
            var pin = StencilArchive.fingerprint(new TreeMap<>());
            db.update(
                    "insert into "
                            + schema
                            + ".promarker_draft"
                            + " values('t','/demo','261219A',?,?,?,?,'src','alice',now(),convert_to('{}','UTF8'))",
                    pin,
                    pin,
                    pin,
                    pin);
            var env =
                    new MockEnvironment()
                            .withProperty("mirel.mcp.db.url", url)
                            .withProperty("mirel.mcp.db.user", "runtime")
                            .withProperty("promarker.review.accounts[0].subject", "bob")
                            .withProperty("promarker.review.accounts[0].login", web)
                            .withProperty("promarker.review.accounts[0].password", secret)
                            .withProperty("promarker.workflow.login", delivery)
                            .withProperty("promarker.workflow.password", secret);
            var identity = mock(McpIdentity.class, RETURNS_DEEP_STUBS);
            var owner = new McpIdentity.Owner("bob", "t");
            var user = new User();
            user.setRoles("USER|ADMIN");
            user.setSystemUserId(UUID.randomUUID());
            var account = new SystemUser();
            account.setEmailVerified(true);
            var member = new UserTenant();
            member.setRoleInTenant("MANAGER");
            when(identity.allowed(owner)).thenReturn(true);
            when(identity.memberships().findByUserIdAndTenantId("bob", "t"))
                    .thenReturn(Optional.of(member));
            when(identity.users().findById("bob")).thenReturn(Optional.of(user));
            when(identity.accounts().findById(user.getSystemUserId()))
                    .thenReturn(Optional.of(account));
            var plugin =
                    new ProMarkerWorkflow(identity, env) {
                        @Override
                        SingleConnectionDataSource connection(String login, String password) {
                            var source = super.connection(login, password);
                            source.setSchema(schema);
                            return source;
                        }
                    };
            var p = new ResourceRef("web", "/demo", "261219A", pin, null, "0");
            assertThrows(AccessDeniedException.class, () -> plugin.inspect("t", "bob", p));
            var actor = new Actor("t", "bob", true);
            assertEquals("ON", plugin.policy(actor, "UNSET", "ON"));
            var target = plugin.inspect("t", "bob", p);
            assertEquals("alice", target.owner());
            var submitted = plugin.changes("t", "bob", p);
            var r =
                    new Execution(
                            "t",
                            "bob",
                            UUID.randomUUID().toString(),
                            UUID.randomUUID().toString(),
                            plugin.operation(),
                            target,
                            Map.of());
            when(identity.allowed(owner)).thenReturn(false);
            assertEquals(Job.FAILED, plugin.execute(r).job());
            when(identity.allowed(owner)).thenReturn(true);
            var result = plugin.execute(r);
            assertEquals(Job.SUCCEEDED, result.job());
            assertEquals(result, plugin.execute(r));
            assertEquals(result, plugin.query(r));
            assertEquals(submitted, plugin.changes("t", "bob", p));
            assertThrows(Invalid.class, () -> plugin.inspect("t", "bob", p));
            db.execute(
                    "update "
                            + schema
                            + ".promarker_reviewer set can_publish=false,can_approve=false");
            assertThrows(AccessDeniedException.class, () -> plugin.changes("t", "bob", p));
            assertEquals(
                    1,
                    db.queryForObject(
                            "select count(*) from " + schema + ".promarker_history",
                            Integer.class));
            try (var session = plugin.connection(web, secret)) {
                var reviewer = new JdbcTemplate(session);
                assertThrows(
                        org.springframework.dao.DataAccessException.class,
                        () -> reviewer.execute("select workflow_result('t',null,null)"));
            }
        } finally {
            db.execute("drop schema if exists " + schema + " cascade");
            db.execute("drop role if exists " + delivery + "," + web);
        }
    }
}
