package jp.vemi.mirel.apps.mste.mcp;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.concurrent.*;
import jp.vemi.mirel.apps.mste.mcp.DraftRegistry.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.junit.jupiter.api.*;
import jp.vemi.mirel.foundation.mcp.McpGateway;
import org.springframework.dao.DataAccessException;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;

@EnabledIfEnvironmentVariable(named="MCP_TEST_DATABASE", matches="disposable")
class DraftRegistryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final String schema = "draft_" + UUID.randomUUID().toString().replace("-", "");
    private final Owner alice = new Owner("alice","tenant");
    private final Owner bob = new Owner("bob","tenant");
    private final String source = "mirel/app@" + "a".repeat(40);
    private JdbcTemplate db;
    private DraftRegistry registry;
    private JdbcTemplate admin;
    private record Sample(byte[] raw, JsonNode reply, Submission submission) {}

    private Sample sample(Owner owner, String text) throws Exception {
        return sample(owner, text, "261219A");
    }

    private Sample sample(Owner owner, String text, String serial) throws Exception {
        var files = new TreeMap<String,byte[]>();
        files.put("stencil-settings.yml", """
            stencil:
              config: {id: /test/record, serial: 261219A, name: Test}
              dataElement: [{id: value}]
              dataDomain: [{id: value, type: text}]
            """.replace("261219A",serial).getBytes());
        files.put("files/value.txt.ftl", (text + " ${value}").getBytes());
        var raw = json.writeValueAsBytes(Map.of("files",files, "inputs",Map.of("value","private-input"),
            "stencilSha256",StencilArchive.fingerprint(files)));
        var result = new HashMap<>(DraftWorker.run(raw));
        result.put("requestSha256",StencilArchive.hash(raw));
        String output = StencilArchive.fingerprint(new TreeMap<>(Map.of("value.txt",(text+" private-input").getBytes())));
        return new Sample(raw, json.valueToTree(result), new Submission(owner, source, serial, StencilArchive.hash(raw), output));
    }

    private JsonNode submit(Sample sample) throws Exception {
        return registry.submit(sample.submission(), sample.raw(), sample.reply());
    }

    @BeforeEach void install() throws Exception {
        String url = System.getenv("DATABASE_URL");
        var ds = new DriverManagerDataSource(url, System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASS"));
        admin = new JdbcTemplate(ds);
        admin.execute("create schema " + schema);
        var isolated = new DriverManagerDataSource(url, ds.getUsername(), ds.getPassword());
        isolated.setSchema(schema);
        db = new JdbcTemplate(isolated);
        installSql("drafts");
        registry = new DraftRegistry(db, owner -> !owner.subject().equals("denied"));
    }

    void installSql(String name) throws Exception {
        var sql = new org.springframework.core.io.ClassPathResource("mcp/" + name + ".sql")
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        db.execute(sql.replaceAll("\\bmirel_mcp\\b", schema));
    }

    @AfterEach void drop() { admin.execute("drop schema if exists " + schema + " cascade"); }

    @Test
    @EnabledIfEnvironmentVariable(named="MCP_TEST_PODMAN", matches="true")
    void isolatedPreviewAndRegistration() throws Exception {
        var controller = new jp.vemi.mirel.apps.mste.application.controller.DraftPreviewController(json);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "registry", registry);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var sample = sample(alice, "isolated");
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/apps/mste/authoring/preview").principal(alice::subject)
            .contentType("application/json").content(sample.raw());
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals(sample.reply(), json.readTree(response.getContentAsByteArray()).required("data"));
        assertEquals(0, count());
        var submit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/apps/mste/authoring/drafts").principal(alice::subject)
            .contentType("application/json").content(sample.raw())
            .header("X-Tenant-ID", alice.tenant()).header("X-ProMarker-Source", source)
            .header("X-ProMarker-Serial", sample.submission().serial())
            .header("X-ProMarker-Request", sample.submission().request())
            .header("X-ProMarker-Output", sample.submission().output());
        var receipt = mvc.perform(submit).andReturn().getResponse();
        assertEquals(200, receipt.getStatus());
        var data = json.readTree(receipt.getContentAsByteArray()).required("data");
        assertEquals("submitted", data.required("mode").asText());
        assertFalse(data.has("outputs"));
        assertEquals(1, count());
        assertEquals(sample.submission().output(), db.queryForObject("select output_sha256 from promarker_draft", String.class));
    }

    private DraftReviews.Decision decision(DraftReviews.Entry e, String action) {
        return new DraftReviews.Decision(e.target(),e.pin(),e.active(),e.event(),action,"CI-123");
    }

    @Test void reviewOfScopedDraftsAndStaleDecisions() throws Exception {
        installCatalog();
        installSql("web-review");
        submit(sample(alice,"first"));
        submit(sample(alice,"second","261219B"));
        submit(sample(new Owner("alice","other"),"private"));
        db.execute("insert into promarker_reviewer values ('tenant','team:one',session_user,'bob',true,true)");
        var reviews = new DraftReviews(db,bob);
        assertEquals(2,reviews.list(0).size());
        assertTrue(new DraftReviews(db,alice).list(0).isEmpty());
        assertTrue(new DraftReviews(db,new Owner("bob","other")).list(0).isEmpty());
        var key = new DraftReviews.Target("team:one","/test/record","261219A");
        assertThrows(AccessDeniedException.class, () -> reviews.detail(new DraftReviews.Target(
            "team:forbidden",key.id(),key.serial())));
        var first = reviews.detail(key);
        assertTrue(first.current().isEmpty());
        assertEquals("first ${value}",first.draft().get("files/value.txt.ftl"));
        var approve = decision(first.entry(),"approve");
        assertThrows(AccessDeniedException.class, () -> reviews.decide(decision(first.entry(),"publish")));
        db.execute("update promarker_reviewer set subject_id='alice'");
        assertThrows(AccessDeniedException.class, () -> reviews.decide(approve));
        assertThrows(AccessDeniedException.class, () -> new DraftReviews(db,alice).decide(approve));
        db.execute("update promarker_reviewer set subject_id='bob'");
        reviews.decide(approve);
        assertThrows(DraftReviews.Conflict.class, () -> reviews.decide(approve));
        var ready = reviews.detail(key);
        var publish = decision(ready.entry(),"publish");
        assertThrows(DataAccessException.class, () -> db.queryForObject("""
            select promarker_web_decide('bob','tenant','team:one','/test/record','261219A',?,'publish',null,'CI',0)
            """,Long.class,publish.pin()));
        reviews.decide(publish);
        var detail = reviews.detail(new DraftReviews.Target(key.scope(),key.id(),"261219B"));
        assertEquals("261219A",detail.entry().active());
        assertEquals(first.draft(),detail.current());
        assertEquals("second ${value}",detail.draft().get("files/value.txt.ftl"));
        assertEquals(List.of("publish","approve"),detail.history().stream().map(DraftReviews.Event::operation).toList());
        db.execute("update promarker_draft set source_files=convert_to('{}','UTF8') where serial='261219B'");
        assertThrows(DraftReviews.Conflict.class, () -> reviews.detail(detail.entry().target()));
    }

    @Test void immutableAndScoped() throws Exception {
        var sample = sample(alice,"abc");
        var proposal = sample.submission();
        assertThrows(AccessDeniedException.class, () -> submit(sample(new Owner("denied","tenant"),"a")));
        assertThrows(Conflict.class, () -> registry.submit(proposal, sample(bob,"new").raw(),sample.reply()));
        assertThrows(Conflict.class, () -> registry.submit(proposal, sample.raw(),sample(bob,"other").reply()));
        assertThrows(Conflict.class, () -> registry.submit(new Submission(alice,source,"261219B",
            proposal.request(),proposal.output()), sample.raw(),sample.reply()));
        assertThrows(Conflict.class, () -> registry.submit(new Submission(alice,source,"261219A",
            proposal.request(),"0".repeat(64)), sample.raw(),sample.reply()));
        assertFalse(submit(sample).get("replayed").asBoolean());
        assertTrue(submit(sample).get("replayed").asBoolean());
        assertThrows(Conflict.class, () -> submit(sample(bob,"abc")));
        assertThrows(Conflict.class, () -> submit(sample(alice,"xyz")));
        assertFalse(submit(sample(new Owner("alice","other"),"xyz")).get("replayed").asBoolean());
        assertEquals(2, count());
        var row = db.queryForMap("select * from promarker_draft where tenant_id='tenant'");
        assertEquals("alice", row.get("submitted_by"));
        assertEquals(source,row.get("source_ref"));
        assertEquals(proposal.output(),row.get("output_sha256"));
        var files = json.readTree((byte[]) row.get("source_files"));
        assertEquals(2,files.size());
        assertTrue(files.has("files/value.txt.ftl") && files.has("stencil-settings.yml"));
        assertFalse(files.has("inputs") || files.has("workbook") || files.has("outputs"));
    }

    private int count() { return db.queryForObject("select count(*) from promarker_draft",Integer.class); }

    @Test void simultaneousSubmissions() throws Exception {
        var sample = sample(alice,"same");
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> run = () -> {
                start.await(5,TimeUnit.SECONDS);
                return submit(sample).get("replayed").asBoolean();
            };
            var x = pool.submit(run);
            var y = pool.submit(run);
            assertNotEquals(x.get(10,TimeUnit.SECONDS),y.get(10,TimeUnit.SECONDS));
        }
        assertEquals(1,count());
    }
    private Long decide(Sample item, String operation, String active) {
        return db.queryForObject("select promarker_decide(?,?,?,?,?,?,?,?)", Long.class, "tenant", "team:one",
            "/test/record", item.submission().serial(), item.reply().get("stencilSha256").asText(), operation,
            active, "CI-123");
    }

    private McpGateway.Actor actor(String user, String tenant, String client) {
        return new McpGateway.Actor(user,tenant,client,Set.of("promarker:read","promarker:generate"));
    }

    private void installCatalog() throws Exception {
        db.execute("create table oauth2_registered_client(client_id varchar(100) primary key)");
        db.execute("insert into oauth2_registered_client values ('cli')");
        db.execute("""
            create table mcp_publication(tenant_id varchar,subject_id varchar,client_id varchar,
                stencil_id varchar,serial varchar,stencil_name varchar,settings_sha256 varchar,revision_sha256 varchar)
            """);
        installSql("catalog");
    }

    @Test void scopedReleaseAndRollback() throws Exception {
        installCatalog();
        var v1 = sample(alice, "first");
        var v2 = sample(alice, "second","261219B");
        submit(v1);
        submit(v2);
        var catalog = new PublishedStencils(db,true,true);
        var gateway = new McpGateway(catalog.catalog(),catalog::permitted,e -> {});
        var user = actor("member","tenant","cli");
        var reader = actor("reader","tenant","cli");
        var args = Map.<String,Object>of("id","/test/record","serial","261219A","inputs",Map.of("value","one"));
        db.execute("""
            insert into promarker_audience values ('tenant','team:one','member','cli',true),
              ('tenant','team:one','reader','cli',false),('tenant','org:other','outside','cli',true)
            """);
        assertThrows(DataAccessException.class, () -> decide(v1,"approve",null));
        db.execute("insert into promarker_reviewer values ('tenant','team:one',session_user,'alice',true,false)");
        assertThrows(DataAccessException.class, () -> decide(v1,"approve",null));
        db.execute("update promarker_reviewer set subject_id='reviewer'");
        assertEquals(1,db.queryForObject("""
            select count(*) from promarker_review('tenant','team:one','/test/record','261219A')
            """,Integer.class));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,"promarker_generate",args));
        decide(v1,"approve",null);
        assertThrows(DataAccessException.class, () -> decide(v1,"publish",null));
        db.execute("update promarker_reviewer set can_publish=true");
        assertThrows(DataAccessException.class, () -> decide(v2,"publish",null));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,"promarker_generate",args));
        String status = "promarker_revision_status";
        var ref = Map.of("id","/test/record","serial","261219A","pin",v1.reply().get("stencilSha256").asText());
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,status,ref));
        decide(v1,"publish",null);
        assertEquals("current", gateway.call(reader,status,ref).get("state"));
        for (var denied : List.of(actor("member","other","cli"), actor("member","tenant","other"),
                actor("outside","tenant","cli"), new McpGateway.Actor("member","tenant","cli",Set.of("promarker:generate"))))
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(denied,status,ref));
        var wrong = new HashMap<>(ref);
        wrong.put("pin","0".repeat(64));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,status,wrong));
        assertEquals(v1.reply().get("stencilSha256").asText(),
            gateway.call(user,"promarker_generate",args).get("stencilSha256"));
        var key = Map.<String,Object>of("id","/test/record","serial","261219A");
        assertEquals(false, gateway.call(reader,"promarker_describe",key).get("generationAllowed"));
        for (var denied : List.of(reader,actor("member","other","cli"),actor("member","tenant","other"),
                actor("outside","tenant","cli")))
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(denied,"promarker_generate",args));
        decide(v2,"approve","261219A");
        assertThrows(DataAccessException.class, () -> decide(v2,"publish",null));
        assertThrows(DataAccessException.class, () -> decide(v2,"rollback","261219A"));
        decide(v2,"publish","261219A");
        var changed = gateway.call(user,status,ref);
        assertEquals("superseded",changed.get("state"));
        assertEquals(List.of("261219B"),changed.get("activeSerials"));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,"promarker_generate",args));
        decide(v1,"rollback","261219B");
        assertEquals("current", gateway.call(user,status,ref).get("state"));
        assertTrue(gateway.call(user,"promarker_generate",args).containsKey("archiveBase64"));
        decide(v1,"retire","261219A");
        assertEquals("retired",gateway.call(user,status,ref).get("state"));
        assertEquals(List.of(),gateway.call(user,status,ref).get("activeSerials"));
        db.execute("delete from promarker_audience where subject_id='member'");
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,status,ref));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,"promarker_generate",args));
        assertEquals(6,db.queryForObject("select count(*) from promarker_history",Integer.class));
    }

    @Test void structuredReleaseUsesOnlyApprovedSnapshot() throws Exception {
        installCatalog();
        var src = new jp.vemi.ste.domain.engine.StencilSource(
            "classpath:/promarker/stencil/samples/example/table/261219C/",
            new org.springframework.core.io.support.PathMatchingResourcePatternResolver());
        var files = StencilArchive.snapshot(src, StencilArchive.hash(src.settings().getContentAsByteArray()));
        Object inputs = json.readValue(files.remove("input.json"),Map.class).get("inputs");
        var pin = StencilArchive.fingerprint(files);
        var raw = json.writeValueAsBytes(Map.of("files",files, "inputs",inputs, "stencilSha256",pin));
        var result = new HashMap<>(DraftWorker.run(raw));
        result.put("requestSha256",StencilArchive.hash(raw));
        var outputs = new TreeMap<String,byte[]>();
        json.valueToTree(result.get("outputs")).fields().forEachRemaining(e ->
            outputs.put(e.getKey(),e.getValue().asText().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        registry.submit(new Submission(alice,source,"261219C",StencilArchive.hash(raw),StencilArchive.fingerprint(outputs)),
            raw,json.valueToTree(result));
        db.execute("insert into promarker_reviewer values ('tenant','org:one',session_user,'reviewer',true,true)");
        db.execute("insert into promarker_audience values ('tenant','org:one','member','cli',true)");
        for (var op : List.of("approve","publish"))
            db.queryForObject("select promarker_decide('tenant','org:one','/example/table','261219C',?,?,null,'CI-123')",
                Long.class,pin,op);
        var catalog = new PublishedStencils(db,true,true);
        var gateway = new McpGateway(catalog.catalog(),catalog::permitted,e -> {});
        var user = actor("member","tenant","cli");
        var args = new HashMap<String,Object>(Map.of("id","/example/table","serial","261219C","inputs",inputs,"pin",pin));
        var preview = gateway.call(user,"promarker_preview",args);
        assertEquals(result.get("files"),preview.get("files"));
        args.put("previewToken",preview.get("previewToken"));
        assertTrue(gateway.call(user,"promarker_generate",args).containsKey("archiveBase64"));
        db.update("update promarker_draft set source_files=?", "{}".getBytes());
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(user,"promarker_generate",args));
    }

    @Test void directPublicationUsesTheExactScopeAndVersion() throws Exception {
        installCatalog();
        installSql("web-review");
        installSql("versions");
        var first = sample(alice,"first");
        var second = sample(alice,"second","261219B");
        submit(first);
        submit(second);
        db.execute("""
            insert into promarker_reviewer values ('tenant','team:one',session_user,'bob',true,true),
              ('tenant','team:two',session_user,'bob',true,true);
            insert into promarker_audience values ('tenant','team:one','member','cli',true);
            insert into promarker_web_audience values ('tenant','team:one','member',true),
              ('tenant','team:two','outside',true),('tenant','team:one','reader',false);
            insert into promarker_policy values ('other','promarker.publish','OFF'),('tenant','other','OFF')
            """);
        var reviews = new DraftReviews(db,bob);
        var key = new DraftReviews.Target("team:one","/test/record","261219A");
        var e = reviews.detail(key).entry();
        var publish = new DraftReviews.Publication(key,e.pin(),null,"1");
        assertThrows(AccessDeniedException.class, () -> reviews.publish(publish));
        decide(first,"approve",null);
        assertThrows(DataAccessException.class, () -> decide(first,"publish",null));
        db.execute("insert into promarker_policy values ('tenant','promarker.publish','ON')");
        assertThrows(AccessDeniedException.class, () -> reviews.publish(publish));
        assertThrows(DataAccessException.class, () -> db.queryForObject(
            "select promarker_publish('bob','tenant','team:one','/test/record','261219A',?,null,1)",Long.class,e.pin()));
        assertThrows(AccessDeniedException.class, () -> new DraftReviews(db,alice).publish(publish));
        var mcp = new PublishedStencils(db,true,true);
        var web = PublishedStencils.web(db,true);
        var tools = new McpGateway(mcp.catalog(),mcp::permitted,x -> {});
        var site = new McpGateway(web.catalog(),web::permitted,x -> {});
        var args = Map.<String,Object>of("id",key.id(),"serial",key.serial(),"inputs",Map.of("value","one"));
        var user = actor("member","tenant","web");
        assertThrows(McpGateway.Rejected.class, () -> site.call(user,"promarker_generate",args));
        db.execute("update promarker_policy set workflow='OFF'");
        assertThrows(AccessDeniedException.class, () -> new DraftReviews(db,new Owner("bob","other")).publish(publish));
        db.execute("update promarker_reviewer set can_publish=false");
        assertThrows(AccessDeniedException.class, () -> reviews.publish(publish));
        db.execute("update promarker_reviewer set can_publish=true");
        assertThrows(DraftReviews.Conflict.class, () -> reviews.publish(new DraftReviews.Publication(key,"bad",null,"1")));
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> perform = () -> {
                gate.await(5,TimeUnit.SECONDS);
                try { reviews.publish(publish); return true; }
                catch (DraftReviews.Conflict conflict) { return false; }
            };
            var one = pool.submit(perform);
            var two = pool.submit(perform);
            assertNotEquals(one.get(10,TimeUnit.SECONDS),two.get(10,TimeUnit.SECONDS));
        }
        assertEquals(1,db.queryForObject("select count(*) from promarker_history where operation='publish'",Integer.class));
        assertEquals(List.of(Map.of("id",key.id(),"serial",key.serial(),"name","Test")),web.webIndex(user));
        assertTrue(web.webIndex(actor("outside","tenant","web")).isEmpty());
        assertTrue(web.webIndex(actor("member","other","web")).isEmpty());
        var zip = site.call(user,"promarker_generate",args);
        assertEquals(zip,tools.call(actor("member","tenant","cli"),"promarker_generate",args));
        for (var denied : List.of(actor("outside","tenant","web"),actor("member","other","web"),actor("reader","tenant","web")))
            assertThrows(McpGateway.Rejected.class, () -> site.call(denied,"promarker_generate",args));
        var next = reviews.detail(new DraftReviews.Target(key.scope(),key.id(),"261219B")).entry();
        reviews.publish(new DraftReviews.Publication(next.target(),next.pin(),next.active(),next.event()));
        assertThrows(McpGateway.Rejected.class, () -> site.call(user,"promarker_generate",args));
        assertThrows(McpGateway.Rejected.class, () -> tools.call(actor("member","tenant","cli"),"promarker_generate",args));
        assertThrows(DraftReviews.Conflict.class, () -> reviews.publish(publish));
    }
    @Test void largeWorkingCopyStillRejectsAMismatchedHeader() throws Exception {
        installCatalog();
        installSql("web-review");
        installSql("versions");
        var work = new WorkingCopies(db,null,registry,null);
        var key = new WorkingCopies.Key("/test/record","261219A",null);
        var padding = "# padding\n".repeat(104_800);
        java.util.function.BiFunction<String,String,Map<String,String>> settings = (id,serial) ->
            Map.of("stencil-settings.yml", "stencil:\n  config: {id: " + id + ", serial: " + serial + "}\n" + padding);
        var matching = settings.apply(key.id(),key.serial());
        assertTrue(matching.get("stencil-settings.yml").length() > 65536);
        var mismatched = List.of(settings.apply(key.id(),"261219B"), settings.apply("/test/other",key.serial()));
        for (var files : mismatched)
            assertThrows(WorkingCopies.HeaderMismatch.class, () -> work.save(bob,new WorkingCopies.Work(key,files)));
        assertTrue(work.list(bob).isEmpty());
        var saved = work.save(bob,new WorkingCopies.Work(key,matching));
        for (var files : mismatched)
            assertThrows(WorkingCopies.HeaderMismatch.class, () -> work.save(bob,new WorkingCopies.Work(saved,files)));
        assertEquals(matching,work.read(bob,saved).files());
        var incomplete = Map.of("stencil-settings.yml", "stencil: [\n" + padding);
        var draft = work.save(bob,new WorkingCopies.Work(saved,incomplete));
        assertEquals(incomplete,work.read(bob,draft).files());
    }
    @Test void workingCopyIsPrivateAndConfirmationDoesNotPublish() throws Exception {
        installCatalog();
        installSql("web-review");
        installSql("versions");
        var work = new WorkingCopies(db,new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.support.JdbcTransactionManager(db.getDataSource())),registry,raw -> {
                var result = new HashMap<>(DraftWorker.run(raw));
                result.put("requestSha256",StencilArchive.hash(raw));
                return json.valueToTree(result);
            });
        var first = sample(alice,"first");
        submit(first);
        db.execute("""
            insert into promarker_reviewer values ('tenant','team:one',session_user,'bob',true,true);
            insert into promarker_policy values ('tenant','promarker.publish','OFF');
            insert into promarker_audience values ('tenant','team:one','member','cli',true);
            insert into promarker_web_audience values ('tenant','team:one','member',true)
            """);
        var reviews = new DraftReviews(db,bob);
        var entry = reviews.list(0).getFirst();
        reviews.publish(new DraftReviews.Publication(entry.target(),entry.pin(),null,"0"));
        var site = PublishedStencils.web(db,true);
        var cli = new PublishedStencils(db,true,true);
        var web = new McpGateway(site.catalog(),site::permitted,e -> {});
        var mcp = new McpGateway(cli.catalog(),cli::permitted,e -> {});
        var args = new HashMap<String,Object>(Map.of("id","/test/record","serial","261219A","inputs",Map.of("value","one")));
        var user = actor("member","tenant","web");
        var consumer = actor("member","tenant","cli");
        var before = web.call(user,"promarker_generate",args);
        var files = new TreeMap<>(reviews.detail(entry.target()).draft());
        files.replaceAll((k,v) -> v.replace("261219A","261219B").replace("first","second"));
        var request = new WorkingCopies.Work(new WorkingCopies.Key("/test/record","261219B",null),files);
        assertThrows(WorkingCopies.IdInUse.class, () -> work.save(bob,
            new WorkingCopies.Work(request.key(),files,true)));
        assertThrows(WorkingCopies.HeaderMismatch.class, () -> work.save(bob,
            new WorkingCopies.Work(new WorkingCopies.Key("/test/record","261219X",null),files)));
        var key = work.save(bob,request);
        assertThrows(DraftReviews.Conflict.class, () -> work.save(bob,request));
        assertThrows(DraftReviews.Conflict.class, () -> work.read(alice,key));
        assertTrue(work.list(new Owner("bob","other")).isEmpty());
        assertEquals(files,work.read(bob,key).files());
        assertEquals(1,count());
        assertEquals(before,web.call(user,"promarker_generate",args));
        assertEquals(before,mcp.call(consumer,"promarker_generate",args));
        var inputs = Map.<String,Object>of("value","two");
        var output = (Map<?,?>)work.test(bob,new WorkingCopies.Test(key,inputs,null),false);
        var confirm = new WorkingCopies.Test(key,inputs,output.get("output").toString());
        assertThrows(WorkingCopies.OutputChanged.class, () -> work.test(bob,new WorkingCopies.Test(key,inputs,"bad"),true));
        assertEquals(1,count());
        work.test(bob,confirm,true);
        assertThrows(DraftReviews.Conflict.class, () -> work.test(bob,confirm,true));
        assertEquals(2,count());
        assertTrue(work.list(bob).isEmpty());
        assertEquals(before,web.call(user,"promarker_generate",args));
        assertEquals(before,mcp.call(consumer,"promarker_generate",args));
        var latest = reviews.list(0).getFirst();
        reviews.publish(new DraftReviews.Publication(latest.target(),latest.pin(),latest.active(),latest.event()));
        args.put("serial","261219B");
        var after = web.call(user,"promarker_generate",args);
        assertNotEquals(before,after);
        assertEquals(after,mcp.call(consumer,"promarker_generate",args));
        assertEquals(latest.pin(),after.get("stencilSha256"));
        var duplicate = work.save(alice,request);
        assertThrows(WorkingCopies.SerialInUse.class, () -> work.test(alice,
            new WorkingCopies.Test(duplicate,inputs,confirm.output()),true));
        assertEquals(files,work.read(alice,duplicate).files());
        assertEquals(2,count());
    }
}
