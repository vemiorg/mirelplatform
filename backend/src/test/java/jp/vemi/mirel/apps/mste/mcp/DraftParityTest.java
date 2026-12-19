package jp.vemi.mirel.apps.mste.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import javax.tools.ToolProvider;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.foundation.mcp.McpGateway;
import jp.vemi.ste.domain.engine.StencilSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Exercise identical bytes before and after a test-only approval. Nothing is published externally. */
class DraftParityTest {
    private final ObjectMapper json = new ObjectMapper();
    @TempDir Path root;

    @ParameterizedTest @ValueSource(strings = {"table", "menu"})
    void draftMatchesPublishedPreviewAndArchive(String name) throws Exception {
        var resolver = new PathMatchingResourcePatternResolver();
        var id = "/example/" + name;
        var serial = "261219C";
        var sample = new StencilSource("classpath:/promarker/stencil/samples" + id + "/" + serial + "/", resolver);
        var files = StencilArchive.snapshot(sample, StencilArchive.hash(sample.settings().getContentAsByteArray()));
        Object inputs = json.readValue(files.remove("input.json"), Map.class).get("inputs");
        String pin = StencilArchive.fingerprint(files);
        byte[] raw = json.writeValueAsBytes(Map.of("files", files, "inputs", inputs, "stencilSha256", pin));
        var ds = new SingleConnectionDataSource("jdbc:h2:mem:", true);
        try (var storage = mockStatic(StorageConfig.class)) {
            storage.when(StorageConfig::getUserStencilDir).thenReturn(root.toString());
            var db = new JdbcTemplate(ds);
            db.execute("""
                create table mcp_publication(tenant_id varchar,subject_id varchar,client_id varchar,
                stencil_id varchar,serial varchar,stencil_name varchar,settings_sha256 varchar,revision_sha256 varchar)
                """);
            var draft = DraftWorker.run(raw);
            assertEquals(0, db.queryForObject("select count(*) from mcp_publication", Integer.class));
            assertFalse(draft.containsKey("previewToken"));
            assertFalse(draft.containsKey("archiveBase64"));
            var directory = root.resolve(id.substring(1)).resolve(serial);
            assertFalse(Files.exists(directory));
            for (var file : files.entrySet()) {
                var dest = directory.resolve(file.getKey());
                Files.createDirectories(dest.getParent());
                Files.write(dest, file.getValue());
            }
            var catalog = new PublishedStencils(db, true);
            var gateway = new McpGateway(catalog.catalog(), catalog::permitted, event -> {});
            var actor = new McpGateway.Actor("user","tenant","cli", Set.of("promarker:read","promarker:generate"));
            var args = new HashMap<String,Object>(Map.of("id",id, "serial",serial, "inputs",inputs, "pin",pin));
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(actor, "promarker_preview", args));
            db.update("insert into mcp_publication values ('tenant','user','cli',?,?,?,?,?)",
                id, serial, name, StencilArchive.hash(files.get(StencilSource.SETTINGS)), pin);
            var preview = gateway.call(actor, "promarker_preview", args);
            assertEquals(draft.get("files"), preview.get("files"));
            assertEquals(draft.get("stencilSha256"), preview.get("stencilSha256"));
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(actor, "promarker_generate", args));
            args.put("previewToken", preview.get("previewToken"));
            var output = gateway.call(actor, "promarker_generate", args);
            var bytes = Base64.getDecoder().decode((String)output.get("archiveBase64"));
            var contents = new TreeMap<String,String>();
            try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    assertTrue(entry.getName().startsWith("generated/"));
                    contents.put(entry.getName().substring(10),
                        new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            assertEquals(draft.get("outputs"), contents);
            files.put("schema.json", "{}".getBytes());
            byte[] stale = json.writeValueAsBytes(Map.of("files", files, "inputs", inputs,
                "stencilSha256", StencilArchive.fingerprint(files)));
            assertThrows(McpGateway.Rejected.class, () -> DraftWorker.run(stale));
        } finally {
            ds.destroy();
        }
    }

    @Test void generatedJavaCompilesAgainstMirelWithoutRunningIt() throws Exception {
        var files = new TreeMap<String,byte[]>();
        files.put(StencilSource.SETTINGS, """
            stencil:
              config: {id: /test/response, serial: 261219A}
              dataElement: [{id: type}]
              dataDomain: [{id: type, type: text, validation: {pattern: '^[A-Z][a-z]+$'}}]
            """.getBytes());
        files.put("files/_type_.java.ftl", """
            import jp.vemi.mirel.foundation.web.api.dto.ApiResponse;
            public record ${type}(String value) {
                public ApiResponse<String> response() { return ApiResponse.success(value); }
            }
            """.getBytes());
        var result = DraftWorker.run(json.writeValueAsBytes(Map.of("files",files, "inputs",Map.of("type","Product"),
            "stencilSha256",StencilArchive.fingerprint(files))));
        var outputs = (Map<?,?>)result.get("outputs");
        assertEquals(Set.of("Product.java"), outputs.keySet());
        var source = Files.writeString(root.resolve("Product.java"), (String)outputs.get("Product.java"));
        var classes = jp.vemi.mirel.foundation.web.api.dto.ApiResponse.class.getProtectionDomain()
            .getCodeSource().getLocation().toURI();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null,null,null,
            "-proc:none", "--release", "21", "-classpath", Path.of(classes).toString(),
            "-d", root.toString(), source.toString()));
        assertTrue(Files.isRegularFile(root.resolve("Product.class")));
    }
}
