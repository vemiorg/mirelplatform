package jp.vemi.mirel.apps.mste.mcp;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.concurrent.*;
import jp.vemi.mirel.apps.mste.mcp.DraftRegistry.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.junit.jupiter.api.*;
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
        var files = new TreeMap<String,byte[]>();
        files.put("stencil-settings.yml", """
            stencil:
              config: {id: /test/record, serial: 261219A, name: Test}
              dataElement: [{id: value}]
              dataDomain: [{id: value, type: text}]
            """.getBytes());
        files.put("files/value.txt.ftl", (text + " ${value}").getBytes());
        var raw = json.writeValueAsBytes(Map.of("files",files, "inputs",Map.of("value","private-input"),
            "stencilSha256",StencilArchive.fingerprint(files)));
        var result = new HashMap<>(DraftWorker.run(raw));
        result.put("requestSha256",StencilArchive.hash(raw));
        String output = StencilArchive.fingerprint(new TreeMap<>(Map.of("value.txt",(text+" private-input").getBytes())));
        return new Sample(raw, json.valueToTree(result), new Submission(owner, source, "261219A", StencilArchive.hash(raw), output));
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
}
