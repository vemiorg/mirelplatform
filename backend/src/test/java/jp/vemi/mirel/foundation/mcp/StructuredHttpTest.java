package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;
import jp.vemi.ste.domain.engine.StencilSource;
import org.apache.catalina.startup.Tomcat;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class StructuredHttpTest {
    final ObjectMapper json = new ObjectMapper();
    final Tomcat server = new Tomcat();
    final HttpClient client = HttpClient.newHttpClient();
    final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1"));
    final Map<String,Map<String,Object>> examples = new HashMap<>();
    final List<McpGateway.Event> audit = new java.util.concurrent.CopyOnWriteArrayList<>();
    String url, token, read;
    McpGateway gateway;

    private String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    @SuppressWarnings("unchecked")
    @BeforeEach void start(@TempDir Path dir) throws Exception {
        db.execute("""
            create table mcp_publication(tenant_id varchar,subject_id varchar,client_id varchar,
            stencil_id varchar,serial varchar,stencil_name varchar,settings_sha256 varchar,revision_sha256 varchar)
            """);
        for (String name : List.of("table","menu")) {
            var id = "/example/" + name;
            var source = StencilSource.resolve(id,"261219C",new PathMatchingResourcePatternResolver());
            var parts = new StringJoiner(", ", "{", "}");
            for (var file : source.files().entrySet())
                parts.add(json.writeValueAsString(file.getKey()) + ": \"" + hash(file.getValue().getContentAsByteArray()) + "\"");
            String pin = hash(source.settings().getContentAsByteArray());
            db.update("insert into mcp_publication values ('tenant','subject','cli',?,'261219C',?,?,?)",
                id, name, pin, hash(parts.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            var req = json.readValue(source.files().get("input.json").getContentAsByteArray(),Map.class);
            req.put("pin",hash(parts.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            examples.put(name,req);
        }
        var issuer = new TestIssuer();
        token = issuer.issue(c -> c.claim("scope","promarker:generate"));
        read = issuer.issue(c -> {});
        var catalog = new PublishedStencils(db,true);
        gateway = new McpGateway(catalog.catalog(), catalog::permitted, audit::add);
        var meta = new McpResourceMetadata(TestIssuer.AUDIENCE,TestIssuer.ISSUER,true);
        var servlet = new McpServlet(gateway,meta,Set.of(),issuer.verifier,(ip,actor) -> 0,
            () -> {},new StructuredWeb(catalog,gateway));
        server.setBaseDir(dir.toString());
        server.setPort(0);
        server.getConnector().setProperty("address","127.0.0.1");
        var app = server.addContext("",dir.toString());
        Tomcat.addServlet(app,"mcp",servlet);
        app.addServletMappingDecoded("/mcp","mcp");
        for (String op : StructuredWeb.OPERATIONS) app.addServletMappingDecoded(StructuredWeb.PREFIX + op,"mcp");
        server.start();
        url = "http://127.0.0.1:" + server.getConnector().getLocalPort();
    }

    @AfterEach void stop() throws Exception {
        server.stop();
        server.destroy();
    }

    JsonNode rpc(String op, Map<String,Object> args, String bearer) throws Exception {
        var msg = Map.of("jsonrpc","2.0","id",1,"method","tools/call",
            "params",Map.of("name","promarker_"+op,"arguments",args));
        var req = HttpRequest.newBuilder(URI.create(url+"/mcp"))
            .header("Authorization","Bearer "+bearer).header("Content-Type","application/json")
            .header("Accept","application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(msg))).build();
        var response = client.send(req,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode());
        return json.readTree(response.body());
    }

    JsonNode call(String op, Map<String,Object> args) throws Exception {
        var reply = rpc(op,args,token);
        assertFalse(reply.has("error"),reply.toString());
        var result = reply.get("result");
        assertFalse(result.path("isError").asBoolean(),result.toString());
        return result.get("structuredContent");
    }

    @Test void directInputsAndOneUsePreview() throws Exception {
        for (var req : examples.values()) {
            var desc = call("describe",Map.of("id",req.get("id"),"serial",req.get("serial")));
            assertEquals(req.get("pin"),desc.get("pin").asText());
            assertTrue(desc.get("inputSchema").has("properties"));
            assertTrue(call("validate",req).get("valid").asBoolean());
            assertTrue(rpc("preview",req,read).has("error"));
            var preview = call("preview",req);
            assertFalse(preview.has("archiveBase64"));
            req.put("previewToken",preview.get("previewToken").asText());
            var output = call("generate",req);
            assertEquals(preview.get("files"),output.get("files"));
            assertEquals(output.get("archiveSha256").asText(),hash(Base64.getDecoder().decode(output.get("archiveBase64").asText())));
            assertTrue(rpc("generate",req,token).at("/result/isError").asBoolean());
        }
    }

    byte[] sheet(boolean bad, boolean formula) throws Exception {
        try (var book = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Definitions");
            sheet.createRow(0).createCell(0).setCellValue("table");
            var other = sheet.createRow(1);
            other.createCell(0).setCellValue("other");
            other.createCell(1).setCellValue("ignored");
            var code = sheet.createRow(2);
            code.createCell(0).setCellValue("product");
            code.createCell(1).setCellValue("code");
            code.createCell(2).setCellValue("string");
            code.createCell(3).setCellValue(false);
            code.createCell(4).setCellValue(12);
            code.createCell(5).setCellValue("by_code");
            var price = sheet.createRow(4);
            price.createCell(0).setCellValue("product");
            price.createCell(1).setCellValue("price");
            price.createCell(2).setCellValue("integer");
            if (bad) price.createCell(3).setCellValue("true");
            else price.createCell(3).setCellValue(true);
            if (formula) other.createCell(2).setCellFormula("1+1");
            book.write(out);
            return out.toByteArray();
        }
    }

    static final String MAPPING = "table-and-indexes-v1";

    HttpResponse<String> upload(byte[] data, String sha, String bearer) throws Exception {
        var args = new HashMap<>(examples.get("table"));
        args.remove("inputs");
        args.put("mapping",MAPPING);
        var builder = HttpRequest.newBuilder(URI.create(url+StructuredWeb.PREFIX+"uploads"))
            .header("Content-Type","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
            .header("X-ProMarker-Input",Base64.getUrlEncoder().encodeToString(json.writeValueAsBytes(args)))
            .header("X-Content-SHA256",sha);
        if (bearer != null) builder.header("Authorization","Bearer "+bearer);
        return client.send(builder.POST(HttpRequest.BodyPublishers.ofByteArray(data)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    Map<String,Object> bound(Map<String,Object> source) {
        var req = new HashMap<>(examples.get("table"));
        var model = (Map<?,?>)req.get("inputs");
        req.put("inputs",Map.of("options",model.get("options"),"module",model.get("module")));
        var binding = new HashMap<>(source);
        binding.put("mapping",MAPPING);
        binding.put("selector", Map.of("tableId","product"));
        req.put("bindings",List.of(binding));
        return req;
    }

    Map<String,Object> fromExcel(byte[] bytes) throws Exception {
        var response = upload(bytes, hash(bytes),token);
        assertEquals(201,response.statusCode(),response.body());
        var receipt = json.readTree(response.body());
        assertEquals(hash(bytes),receipt.get("sha256").asText());
        return bound(Map.of("uploadId",receipt.get("uploadId").asText(),"sha256",hash(bytes)));
    }

    @Test void originalWorkbookMatchesInlineAndRetainsCell() throws Exception {
        byte[] bytes = sheet(false,false);
        assertEquals(401,upload(bytes,hash(bytes),null).statusCode());
        assertEquals(422,upload(bytes,"wrong",token).statusCode());
        byte[] formula = sheet(false,true);
        assertEquals(422,upload(formula,hash(formula),token).statusCode());
        var inline = new HashMap<>(examples.get("table"));
        var req = fromExcel(bytes);
        assertTrue(call("validate",req).get("valid").asBoolean());
        var preview = call("preview",req);
        assertEquals(call("preview",inline).get("files"),preview.get("files"));
        inline.put("previewToken",preview.get("previewToken").asText());
        assertTrue(rpc("generate",inline,token).at("/result/isError").asBoolean());
        req.put("previewToken",preview.get("previewToken").asText());
        assertEquals(preview.get("files"),call("generate",req).get("files"));
        var broken = fromExcel(sheet(true,false));
        var diag = rpc("validate",broken,token).at("/result/structuredContent/diagnostics/0");
        assertEquals("type",diag.path("code").asText(),diag.toString());
        assertEquals("Definitions!D5",diag.path("cell").asText());
        assertEquals("/table/columns/1/nullable",diag.path("pointer").asText());
        broken.put("inputs",inline.get("inputs"));
        assertEquals("source_conflict",rpc("validate",broken,token).at("/result/structuredContent/diagnostics/0/code").asText());
        var conflict = new HashMap<String,Object>();
        conflict.put("indexes",null);
        broken.put("inputs",conflict);
        assertEquals("source_conflict",rpc("validate",broken,token).at("/result/structuredContent/diagnostics/0/code").asText());
        assertTrue(audit.stream().anyMatch(e -> e.operation().equals("promarker_upload")));
    }

    @Test void samePublicationDoesNotShareReceiptsOrPreviewsAcrossActors() throws Exception {
        var req = fromExcel(sheet(false,false));
        var inline = examples.get("table");
        inline.put("previewToken",call("preview",inline).get("previewToken").asText());
        var scopes = Set.of("promarker:read","promarker:generate");
        for (var other : List.of(new McpGateway.Actor("other","tenant","cli",scopes),
                                  new McpGateway.Actor("subject","other","cli",scopes),
                                  new McpGateway.Actor("subject","tenant","other",scopes))) {
            db.update("""
                insert into mcp_publication select ?,?,?,stencil_id,serial,stencil_name,settings_sha256,revision_sha256
                from mcp_publication where tenant_id='tenant' and subject_id='subject' and client_id='cli'
                """,other.tenant(),other.subject(),other.client());
            assertEquals(true,gateway.call(other,"promarker_validate",inlineWithoutToken(inline)).get("valid"));
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(other,"promarker_validate",req));
            assertThrows(McpGateway.Rejected.class, () -> gateway.call(other,"promarker_generate",inline));
        }
        assertTrue(call("generate",inline).has("archiveSha256"));
    }

    private static Map<String,Object> inlineWithoutToken(Map<String,Object> req) {
        var copy = new HashMap<>(req);
        copy.remove("previewToken");
        return copy;
    }

    @Test void invalidRelationsAndChangedInputsAreRejected() throws Exception {
        var req = examples.get("table");
        var before = call("preview",req);
        var model = (Map<?,?>)req.get("inputs");
        var table = (Map<?,?>)model.get("table");
        var cols = (List<?>)table.get("columns");
        req.put("inputs",Map.of("module",model.get("module"),"options",model.get("options"),
            "indexes",model.get("indexes"),"table",Map.of("name","product","columns",List.of(cols.getFirst(),cols.getFirst()))));
        assertEquals("duplicate",rpc("validate",req,token).at("/result/structuredContent/diagnostics/0/code").asText());
        req.put("inputs",Map.of("module",model.get("module"),"options",model.get("options"),
            "indexes",List.of(Map.of("name","idx","keys",List.of("unknown"))),"table",table));
        var error = rpc("validate",req,token).at("/result/structuredContent/diagnostics/0");
        assertEquals("reference",error.path("code").asText());
        assertEquals("/indexes/0/keys/0",error.path("pointer").asText());
        req.put("inputs",Map.of("module","other","options",model.get("options"),
            "indexes",model.get("indexes"),"table",table));
        req.put("previewToken",before.get("previewToken").asText());
        assertEquals("stale_preview",rpc("generate",req,token).at("/result/structuredContent/diagnostics/0/code").asText());
    }

    @Test void managedAccessIsRecheckedEvenWithCachedWorkbook() throws Exception {
        db.execute("""
            create table mcp_workbook(tenant_id varchar,subject_id varchar,client_id varchar,
            stencil_id varchar,serial varchar,settings_sha256 varchar,mapping_id varchar,source_id varchar,
            revision varchar,selector_json varchar,expires_at timestamp,content_sha256 varchar,content bytea)
            """);
        byte[] bytes = sheet(false,false);
        db.update("""
            insert into mcp_workbook values ('tenant','subject','cli','/example/table','261219C',?,?,
            'ledger','R7','{"tableId":"product"}',current_timestamp+interval '1' day,?,?)
            """,db.queryForObject("select settings_sha256 from mcp_publication where stencil_name='table'",String.class),MAPPING,hash(bytes),bytes);
        var req = bound(Map.of("source","ledger","revision","R7","sha256",hash(bytes)));
        var preview = call("preview",req);
        assertEquals(call("preview",examples.get("table")).get("files"),preview.get("files"));
        var wrongKind = bound(Map.of("uploadId","managed:ledger/R7","sha256",hash(bytes)));
        assertTrue(rpc("validate",wrongKind,token).at("/result/isError").asBoolean());
        db.update("delete from mcp_workbook");
        req.put("previewToken",preview.get("previewToken").asText());
        assertTrue(rpc("generate",req,token).at("/result/isError").asBoolean());
    }

    @Test void defaultCatalogValidatesStructuredInputsWithoutGeneration() {
        var actor = new McpGateway.Actor("subject","tenant","cli",Set.of("promarker:read","promarker:generate"));
        var catalog = new PublishedStencils(db);
        var reader = new McpGateway(catalog.catalog(),catalog::permitted,audit::add);
        var id = Map.of("id","/example/table","serial","261219C");
        assertTrue(reader.call(actor,"promarker_describe",id).containsKey("inputSchema"));
        assertEquals(true,reader.call(actor,"promarker_validate",examples.get("table")).get("valid"));
        assertTrue(reader.list(actor).stream().noneMatch(tool ->
            Set.of("promarker_preview","promarker_generate").contains(tool.get("name"))));
        db.update("delete from mcp_publication where stencil_id='/example/table'");
        assertThrows(McpGateway.Rejected.class, () -> reader.call(actor,"promarker_describe",id));
    }

    @Test void rejectsExcessiveInputs() throws Exception {
        var req = examples.get("menu");
        Object deep = "end";
        for (int i=0; i<10; i++) deep = List.of(deep);
        for (var value : List.of("a".repeat(4097), Collections.nCopies(2001,1), deep)) {
            req.put("inputs",Map.of("sections",value));
            var issue = rpc("validate",req,token);
            assertEquals("limit",issue.at("/result/structuredContent/diagnostics/0/code").asText());
        }
        var oversized = HttpRequest.newBuilder(URI.create(url+StructuredWeb.PREFIX+"validate"))
            .header("Authorization","Bearer "+token).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(" ".repeat(65537))).build();
        assertEquals(413,client.send(oversized,HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test void webAndMcpUseTheSameRules() throws Exception {
        var args = new HashMap<>(examples.get("menu"));
        args.put("stencilCanonicalName",args.remove("id"));
        args.put("serialNo",args.remove("serial"));
        var req = HttpRequest.newBuilder(URI.create(url+StructuredWeb.PREFIX+"preview"))
            .header("Authorization","Bearer "+token).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("content",args)))).build();
        var web = client.send(req,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,web.statusCode());
        assertEquals(call("preview",examples.get("menu")).get("files"), json.readTree(web.body()).at("/data/files"));
    }

    @Test void pinValidationDiagnosticsAndRevocation() throws Exception {
        var args = examples.get("menu");
        var broken = json.valueToTree(args);
        ((com.fasterxml.jackson.databind.node.ObjectNode)broken.at("/inputs/sections/0/actions/0")).remove("visible");
        var diag = rpc("validate",json.convertValue(broken, new com.fasterxml.jackson.core.type.TypeReference<>(){}),token)
            .at("/result/structuredContent/diagnostics/0");
        assertEquals("/sections/0/actions/0/visible",diag.path("pointer").asText(),diag.toString());
        var preview = call("preview",args);
        args.put("previewToken",preview.get("previewToken").asText());
        db.update("update mcp_publication set revision_sha256=null");
        assertTrue(rpc("generate",args,token).has("error"));
        var table = examples.get("table");
        table.put("pin","old");
        assertEquals("stale_revision",rpc("validate",table,token).at("/result/structuredContent/diagnostics/0/code").asText());
        table.put("pin",call("describe",Map.of("id",table.get("id"),"serial",table.get("serial"))).get("pin").asText());
        table.put("inputs",Map.of("unknownKey","not-public"));
        var response = rpc("validate",table,token);
        assertTrue(response.at("/result/isError").asBoolean());
        assertFalse(response.toString().contains("unknownKey"));
        assertFalse(response.toString().contains("not-public"));
    }

    @Test @EnabledIfEnvironmentVariable(named="MCP_TEST_PYTHON", matches=".+")
    void pythonCli(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("definitions.xlsx"),sheet(false,false));
        var cmd = new ProcessBuilder(System.getenv("MCP_TEST_PYTHON"), "-I",
            Path.of("../tools/mcp/check_structured.py").toAbsolutePath().toString())
            .directory(dir.toFile()).inheritIO();
        cmd.environment().put("MIREL_MCP_URL",url+"/mcp");
        cmd.environment().put("MIREL_MCP_TOKEN",token);
        cmd.environment().put("PROMARKER_OUTPUT",dir.toAbsolutePath().toString());
        var process = cmd.start();
        try {
            assertTrue(process.waitFor(75,TimeUnit.SECONDS));
            assertEquals(0,process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test @EnabledIfEnvironmentVariable(named="MCP_TEST_DATABASE", matches="disposable")
    void installedPostgresWorkbookGrants() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(System.getenv("DATABASE_URL"),
                System.getenv("DATABASE_USER"), System.getenv("DATABASE_PASS"))) {
            connection.setAutoCommit(false);
            try {
                // McpBrowserTest owns mirel_mcp for its application context. Keep this install
                // transaction-local and independent of test order on the same disposable DB.
                String schema = "workbook_" + UUID.randomUUID().toString().replace("-", "");
                for (String script : List.of("bootstrap.sql", "postgresql.sql", "generation.sql", "workbooks.sql")) {
                    var resource = new org.springframework.core.io.ClassPathResource("mcp/" + script);
                    String sql = resource.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                        .replaceAll("\\bmirel_mcp\\b", schema);
                    org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,
                        new org.springframework.core.io.ByteArrayResource(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                var pg = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
                pg.update("insert into oauth2_registered_client(id,client_id,client_name,client_authentication_methods," +
                    "authorization_grant_types,scopes,client_settings,token_settings) values ('1','cli','cli','none','x','x','{}','{}')");
                String pin = db.queryForObject("select settings_sha256 from mcp_publication where stencil_name='table'",String.class);
                var digest = db.queryForObject("select revision_sha256 from mcp_publication where stencil_name='table'",String.class);
                pg.update("insert into mcp_publication values ('tenant','subject','cli','/example/table','261219C','table',?,?)",
                    pin,digest);
                byte[] bytes = sheet(false,false);
                pg.update("""
                    insert into mcp_workbook values ('tenant','subject','cli','/example/table','261219C',?,?,
                    'ledger','R7','{"tableId":"product"}',current_timestamp+interval '1 day',?,?)
                    """,pin,MAPPING,hash(bytes),bytes);
                var published = new PublishedStencils(pg,true);
                var tools = new McpGateway(published.catalog(),published::permitted,audit::add);
                var actor = new McpGateway.Actor("subject","tenant","cli",Set.of("promarker:read","promarker:generate"));
                var req = bound(Map.of("source","ledger","revision","R7","sha256",hash(bytes)));
                var preview = tools.call(actor,"promarker_preview",req);
                assertEquals(call("preview",examples.get("table")).get("files"),
                    json.valueToTree(preview.get("files")));
                pg.update("update mcp_workbook set expires_at=current_timestamp-interval '1 second'");
                assertThrows(McpGateway.Rejected.class, () -> tools.call(actor,"promarker_validate",req));
            } finally {
                connection.rollback();
            }
        }
    }
}
