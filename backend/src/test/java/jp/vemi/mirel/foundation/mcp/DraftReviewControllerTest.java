package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import jp.vemi.mirel.apps.mste.mcp.Audience;
import static jp.vemi.mirel.apps.mste.mcp.Audience.Access.*;
import static org.mockito.Mockito.*;
import java.time.Duration;
import jp.vemi.mirel.foundation.abst.dao.entity.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import java.util.regex.Pattern;
import jp.vemi.mirel.apps.mste.mcp.DraftReviews.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import jp.vemi.mirel.foundation.service.EmailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;

class DraftReviewControllerTest {
    @Test @SuppressWarnings("unchecked")
    void codesAreBoundToExactDecisionAndSingleUse() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        var mail = mock(EmailService.class);
        ValueOperations<String,String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        var store = new HashMap<String,String>();
        when(ops.setIfAbsent(anyString(),eq("1"),eq(Duration.ofMinutes(1)))).thenReturn(true,true,true,false);
        doAnswer(i -> store.put(i.getArgument(0),i.getArgument(1))).when(ops)
            .set(anyString(),anyString(),eq(Duration.ofMinutes(5)));
        when(ops.getAndDelete(anyString())).thenAnswer(i -> store.remove((String)i.getArgument(0)));
        var otp = new ReviewConfirmation(redis,mail);
        var owner = new Owner("bob","tenant");
        var email = "review@example.invalid";
        var key = new Target("team:one","/test/record","261219A");
        var approve = new Decision(key,"a".repeat(64),null,"0","approve","CI-123");
        var publish = new Decision(key,approve.pin(),null,"0","publish","CI-123");
        for (int attempt=1;attempt<=3;attempt++) {
            otp.send(owner,email,approve);
            var body = ArgumentCaptor.forClass(String.class);
            verify(mail,times(attempt)).sendPlainTextEmail(eq(email),anyString(),body.capture());
            var matcher = Pattern.compile(" ([0-9]{8})\\s*$").matcher(body.getValue());
            assertTrue(matcher.find());
            String code = matcher.group(1);
            if (attempt == 1)
                assertThrows(AccessDeniedException.class, () -> otp.verify(owner,email,publish,code));
            else if (attempt == 2)
                assertThrows(AccessDeniedException.class, () -> otp.verify(owner,"other@example.invalid",approve,code));
            else otp.verify(owner,email,approve,code);
            assertThrows(AccessDeniedException.class, () -> otp.verify(owner,email,approve,code));
        }
        assertThrows(ReviewConfirmation.TooFrequent.class, () -> otp.send(owner,email,approve));
    }

    @Test void noMcpTokenOrCrossAccountAccessOrRuntimeLogin() {
        var env = new MockEnvironment().withProperty("mirel.mcp.db.url","jdbc:postgresql://localhost/unused")
            .withProperty("mirel.mcp.db.user","runtime").withProperty("promarker.review.accounts[0].subject","bob")
            .withProperty("promarker.review.accounts[0].login","reviewer")
            .withProperty("promarker.review.accounts[0].password","example");
        var identity = mock(McpIdentity.class);
        when(identity.subject("mcp")).thenThrow(new AccessDeniedException("not a web token"));
        when(identity.subject("web")).thenReturn("bob");
        var controller = new DraftReviewController(identity,env,null,null);
        assertEquals(403,controller.list("Bearer mcp","tenant",()->"bob",0).getStatusCode().value());
        assertEquals(403,controller.list("Bearer web","tenant",()->"alice",0).getStatusCode().value());
        assertEquals(403,controller.list("Bearer web","tenant",()->"bob",0).getStatusCode().value());
        env.setProperty("promarker.review.accounts[0].login","runtime");
        assertThrows(IllegalArgumentException.class, () -> new DraftReviewController(identity,env,null,null));
    }

    @Test @EnabledIfEnvironmentVariable(named="MCP_TEST_DATABASE", matches="disposable")
    @SuppressWarnings("unchecked")
    void webLoginCanOnlyApproveWithVerifiedEmailAndAssignedScope() throws Exception {
        String url = System.getenv("DATABASE_URL");
        var admin = new JdbcTemplate(new DriverManagerDataSource(url,System.getenv("DATABASE_USER"),System.getenv("DATABASE_PASS")));
        String schema = "review_" + UUID.randomUUID().toString().replace("-","");
        String role = schema + "_web";
        String password = UUID.randomUUID().toString();
        admin.execute("create role " + role + " login password '" + password + "'");
        try {
            admin.execute("create schema " + schema);
            admin.execute("create table " + schema + ".oauth2_registered_client(client_id varchar(100) primary key)");
            admin.execute("create table " + schema + ".mcp_publication(tenant_id varchar,subject_id varchar,client_id varchar," +
                "stencil_id varchar,serial varchar,stencil_name varchar,settings_sha256 varchar,revision_sha256 varchar)");
            for (String file : List.of("drafts","catalog","web-review","versions","audience")) {
                var sql = new org.springframework.core.io.ClassPathResource("mcp/" + file + ".sql")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                admin.execute(sql.replace("mirel_mcp",schema));
            }
            admin.execute("grant usage on schema " + schema + " to " + role);
            admin.execute("grant select on " + schema + ".promarker_queue," + schema + ".promarker_review_log to " + role);
            admin.execute("grant execute on function " + schema + ".promarker_review," + schema + ".promarker_web_decide to " + role);
            admin.execute("grant select on " + schema + ".promarker_managed," + schema + ".promarker_permissions,"
                + schema + ".promarker_permissions_log to " + role);
            admin.execute("grant execute on function " + schema + ".promarker_set_access to " + role);
            admin.execute("insert into " + schema + ".oauth2_registered_client values ('cli')");
            admin.update("insert into " + schema + ".promarker_reviewer values ('tenant','team:one',?,'bob',true,false)",role);
            String pin = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
            admin.update("insert into " + schema + ".promarker_draft values ('tenant','/example','261219A',?,?,?,?,"
                + "'org/app','alice',now(),convert_to('{}','UTF8'))",pin,pin,pin,pin);
            var env = new MockEnvironment().withProperty("promarker.review.access-enabled","true")
                .withProperty("mirel.mcp.client.id","cli").withProperty("promarker.review.legacy-approval","true").withProperty("mirel.mcp.db.url",url).withProperty("mirel.mcp.db.user","runtime")
                .withProperty("promarker.review.accounts[0].subject","bob").withProperty("promarker.review.accounts[0].login",role)
                .withProperty("promarker.review.accounts[0].password",password);
            var identity = mock(McpIdentity.class,RETURNS_DEEP_STUBS);
            var owner = new Owner("bob","tenant");
            var user = new User();
            user.setRoles("USER|ADMIN");
            user.setSystemUserId(UUID.randomUUID());
            var account = new SystemUser();
            account.setEmail("review@example.invalid");
            var member = new UserTenant();
            member.setRoleInTenant("MANAGER");
            when(identity.subject("web")).thenReturn("bob");
            when(identity.allowed(owner)).thenReturn(true);
            when(identity.memberships().findByUserIdAndTenantId("bob","tenant")).thenReturn(Optional.of(member));
            when(identity.users().findById("bob")).thenReturn(Optional.of(user));
            when(identity.accounts().findById(user.getSystemUserId())).thenReturn(Optional.of(account));
            var redis = mock(StringRedisTemplate.class);
            ValueOperations<String,String> ops = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(ops);
            when(ops.setIfAbsent(anyString(),eq("1"),eq(Duration.ofMinutes(1)))).thenReturn(true);
            var mail = mock(EmailService.class);
            var api = new DraftReviewController(identity,env,redis,mail) {
                @Override SingleConnectionDataSource connect(Account account) {
                    var connection = super.connect(account);
                    connection.setSchema(schema);
                    return connection;
                }
            };
            assertEquals(403,api.list("Bearer web","tenant",()->"bob",0).getStatusCode().value());
            account.setEmailVerified(true);
            var key = new Target("team:one","/example","261219A");
            assertEquals(200,api.detail("Bearer web","tenant",()->"bob",key).getStatusCode().value());
            var d = new Decision(key,pin,null,"0","approve","CI-123");
            assertEquals(200,api.challenge("Bearer web","tenant",()->"bob",d).getStatusCode().value());
            var hash = ArgumentCaptor.forClass(String.class);
            verify(ops).set(anyString(), hash.capture(),eq(Duration.ofMinutes(5)));
            when(ops.getAndDelete(anyString())).thenReturn(hash.getValue());
            var body = ArgumentCaptor.forClass(String.class);
            verify(mail).sendPlainTextEmail(eq(account.getEmail()),anyString(),body.capture());
            String code = body.getValue().strip().substring(body.getValue().strip().length()-8);
            var request = new DraftReviewController.Confirmation(d,code);
            assertEquals(200,api.decide("Bearer web","tenant",()->"bob",request).getStatusCode().value());
            assertEquals("bob",admin.queryForObject("select actor from " + schema + ".promarker_history",String.class));
            var publish = new Decision(key,pin,null,"1","publish","CI-123");
            assertEquals(403,api.challenge("Bearer web","tenant",()->"bob",publish).getStatusCode().value());
            var grant = new Audience.Change("team:one","alice",null,NONE,READ,"0");
            var recipient = new Owner("alice","tenant");
            when(identity.allowed(recipient)).thenReturn(true);
            assertEquals(403,api.access("Bearer web","tenant",()->"bob",grant).getStatusCode().value());
            admin.execute("update " + schema + ".promarker_reviewer set manage_audience=true");
            assertEquals(403,api.access("Bearer web","tenant",()->"bob","team:two").getStatusCode().value());
            assertEquals(403,api.access("Bearer web","other",()->"bob",grant).getStatusCode().value());
            assertEquals(403,api.access("Bearer web","tenant",()->"bob",
                new Audience.Change("team:one","bob",null,NONE,READ,"0")).getStatusCode().value());
            assertEquals(403,api.access("Bearer web","tenant",()->"bob",
                new Audience.Change("team:one","alice","unknown",NONE,READ,"0")).getStatusCode().value());
            assertEquals(200,api.access("Bearer web","tenant",()->"bob",grant).getStatusCode().value());
            assertEquals(409,api.access("Bearer web","tenant",()->"bob",grant).getStatusCode().value());
            var cli = new Audience.Change("team:one","alice","cli",NONE,GENERATE,"1");
            assertEquals(200,api.access("Bearer web","tenant",()->"bob",cli).getStatusCode().value());
            var view = (Map<?,?>)api.access("Bearer web","tenant",()->"bob","team:one").getBody();
            var snapshot = (Audience.Snapshot)view.get("snapshot");
            assertEquals(2,snapshot.grants().size());
            assertEquals("bob",snapshot.history().getFirst().actor());
            when(identity.allowed(recipient)).thenReturn(false);
            assertEquals(403,api.access("Bearer web","tenant",()->"bob",
                new Audience.Change("team:one","alice",null,READ,GENERATE,"2")).getStatusCode().value());
            assertEquals(200,api.access("Bearer web","tenant",()->"bob",
                new Audience.Change("team:one","alice",null,READ,NONE,"2")).getStatusCode().value());
            assertEquals(1,admin.queryForObject("select count(*) from "+schema+".promarker_audience",Integer.class));
            assertEquals(0,admin.queryForObject("select count(*) from "+schema+".promarker_web_audience",Integer.class));
            when(identity.allowed(recipient)).thenReturn(true);
            assertEquals(409,api.access("Bearer web","tenant",()->"bob",grant).getStatusCode().value());
            assertEquals(3,admin.queryForObject("select count(*) from "+schema+".promarker_access_event",Integer.class));
            member.setRoleInTenant("MEMBER");
            assertEquals(403,api.list("Bearer web","tenant",()->"bob",0).getStatusCode().value());
        } finally {
            admin.execute("drop schema if exists " + schema + " cascade");
            admin.execute("drop role " + role);
        }
    }
}
