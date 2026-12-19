package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;
import static jp.vemi.mirel.foundation.mcp.McpResourceMetadata.*;
import com.fasterxml.jackson.databind.*;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class PublishedInputTest {
    @TempDir Path root;
    private final ObjectMapper json = new ObjectMapper();
    private final SingleConnectionDataSource ds = new SingleConnectionDataSource("jdbc:h2:mem:", true);
    private final JdbcTemplate db = new JdbcTemplate(ds);
    private final McpGateway.Actor actor = new McpGateway.Actor("user", "org", "client", Set.of(READ, GENERATE));
    private final McpGateway.Actor reader = new McpGateway.Actor("user", "org", "client", Set.of(READ));
    private final Map<String,String> revision = Map.of("id","/team/service","serial","261218A");
    private MockedStatic<StorageConfig> storage;
    private McpGateway gateway;

    @BeforeEach void publish() throws Exception {
        storage = mockStatic(StorageConfig.class);
        storage.when(StorageConfig::getUserStencilDir).thenReturn(root.toString());
        var dir = Files.createDirectories(root.resolve("team/service/261218A"));
        var settings = Files.writeString(dir.resolve("stencil-settings.yml"), """
            stencil:
              config: {id: /team/service, name: Service, serial: 261218A}
              dataElement: [{id: serviceId}, {id: size}, {id: mode}, {id: copy}, {id: internal}]
              dataDomain:
                - id: serviceId
                  type: text
                  mcpPublicConstraints: true
                  validation: {required: true, minLength: 2, maxLength: 12, pattern: '^[a-z][a-zA-Z]+$', errorMessage: secret-error}
                - {id: size, type: number, validation: {minLength: 1, maxLength: 5}}
                - {id: mode, type: select, mcpPublicConstraints: true, options: [{value: api, label: private-label}, ui]}
                - {id: copy, type: text, reference: serviceId}
                - {id: internal, type: text, value: private-default, validation: {required: true, pattern: private}, options: [private-default]}
            """);
        var template = Files.writeString(dir.resolve("service.ftl"), "service=${copy}");
        var sha = MessageDigest.getInstance("SHA-256");
        var settingsHash = HexFormat.of().formatHex(sha.digest(Files.readAllBytes(settings)));
        var fileHash = HexFormat.of().formatHex(sha.digest(Files.readAllBytes(template)));
        var manifest = "{\"service.ftl\": \"" + fileHash + "\", \"stencil-settings.yml\": \"" + settingsHash + "\"}";
        var approved = HexFormat.of().formatHex(sha.digest(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        db.execute("""
            create table mcp_publication(tenant_id varchar, subject_id varchar, client_id varchar,
              stencil_id varchar, serial varchar, stencil_name varchar, settings_sha256 varchar, revision_sha256 varchar)
            """);
        db.update("insert into mcp_publication values ('org','user','client','/team/service','261218A','Service',?,?)",
            settingsHash, approved);
        var published = new PublishedStencils(db, true);
        gateway = new McpGateway(published.catalog(), published::permitted, ignored -> {});
    }

    @AfterEach void close() {
        storage.close();
        ds.destroy();
    }

    @Test void describeMatchesValidationWithoutDisclosingDefaultsOrExtensions() {
        var result = json.valueToTree(gateway.call(actor,"promarker_describe",revision));
        assertFalse(result.toString().contains("private"));
        assertFalse(result.toString().contains("secret"));
        var fields = result.path("inputs");
        assertEquals("^[a-z][a-zA-Z]+$", fields.at("/0/validation/pattern").asText());
        assertEquals(12, fields.at("/0/validation/maxLength").asInt());
        assertEquals(1, fields.at("/1/validation/minimum").asInt());
        assertEquals(5, fields.at("/1/validation/maximum").asInt());
        assertEquals(json.valueToTree(List.of("api","ui")), fields.at("/2/options"));
        assertTrue(fields.at("/2/validation/required").asBoolean());
        assertTrue(fields.at("/3/readOnly").asBoolean());
        assertTrue(fields.at("/4/hasDefault").asBoolean());
    }

    @Test void previewAndGenerationDependOnTheSpecificPublicationAndScope() {
        var request = new HashMap<String,Object>(revision);
        request.put("inputs", Map.of("serviceId","order","mode","api"));
        assertTrue(gateway.list(reader).stream().noneMatch(t -> t.get("name").equals("promarker_preview")));
        assertThrows(McpGateway.Rejected.class, () -> gateway.call(reader, "promarker_preview", request));
        assertEquals(false, gateway.call(reader,"promarker_describe",revision).get("generationAllowed"));
        assertEquals(true, gateway.call(actor,"promarker_describe",revision).get("generationAllowed"));
        var preview = gateway.call(actor, "promarker_preview", request);
        var generated = gateway.call(actor, "promarker_generate", request);
        assertEquals(Set.of("id","serial","files","stencilSha256"), preview.keySet());
        assertEquals(generated.get("files"), preview.get("files"));
        assertEquals(generated.get("stencilSha256"), preview.get("stencilSha256"));
        assertNotNull(generated.get("archiveBase64"));
        db.update("insert into mcp_publication select tenant_id,subject_id,client_id,'/other',serial,stencil_name,settings_sha256,revision_sha256 from mcp_publication");
        db.update("update mcp_publication set revision_sha256=null where stencil_id='/team/service'");
        assertEquals(false, gateway.call(actor,"promarker_describe",revision).get("generationAllowed"));
        for (String tool : List.of("promarker_preview", "promarker_generate")) {
            var rejected = assertThrows(McpGateway.Rejected.class, () -> gateway.call(actor, tool, request));
            assertEquals("unavailable", rejected.getMessage());
        }
    }

    private JsonNode error(String operation, Map<String,Object> values) {
        var protocol = new McpProtocol(gateway, new JacksonMcpJsonMapper(json));
        var args = new HashMap<String,Object>(revision);
        args.put("inputs", values);
        var request = new JSONRPCRequest("2.0", "tools/call", 1, Map.of("name","promarker_"+operation,"arguments",args));
        var response = protocol.handleRequest(McpTransportContext.create(Map.of("actor",actor)), request).block();
        JsonNode result = json.valueToTree(response.result());
        assertTrue(result.path("isError").asBoolean());
        assertEquals("invalid_inputs", result.at("/structuredContent/error").asText());
        assertFalse(result.toString().contains("secret"));
        return result.at("/structuredContent/errors");
    }

    @Test void machineReadableErrorsIdentifyTheBrokenRuleAndNeverEchoSubmittedValues() {
        for (var op : List.of("validate","generate","preview")) {
            var errors = error(op, Map.of("serviceId","1secret","size",6,"mode","secret"));
            assertEquals(json.valueToTree(List.of(Map.of("field","serviceId","code","PATTERN_MISMATCH"),
                Map.of("field","size","code","ABOVE_MAXIMUM"), Map.of("field","mode","code","INVALID_OPTION"))), errors);
        }
        assertEquals("REQUIRED", error("validate", Map.of()).at("/0/code").asText());
        assertEquals("UNKNOWN_FIELD", error("validate", Map.of("secret-key","secret")).at("/0/code").asText());
        assertEquals("READ_ONLY", error("validate", Map.of("copy","secret")).at("/0/code").asText());
        assertEquals("TYPE_MISMATCH", error("validate", Map.of("serviceId",12)).at("/0/code").asText());
        assertEquals("TOO_SHORT", error("validate", Map.of("serviceId","x")).at("/0/code").asText());
    }
}
