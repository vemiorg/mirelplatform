package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.net.http.*;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import jp.vemi.mirel.apps.mste.mcp.ProMarkerReadTools;

class McpHttpTest {
    private final Tomcat server = new Tomcat();
    private String token;
    private TestIssuer issuer;
    private final AtomicBoolean member = new AtomicBoolean(true);
    private final AtomicBoolean unavailable = new AtomicBoolean();
    private final AtomicBoolean auditDown = new AtomicBoolean();
    private final AtomicBoolean limited = new AtomicBoolean();
    private final List<McpGateway.Event> events = new CopyOnWriteArrayList<>();
    private final HttpClient client = HttpClient.newHttpClient();
    private URI endpoint;

    @BeforeEach void start(@TempDir Path dir) throws Exception {
        server.setBaseDir(dir.toString());
        server.setPort(0);
        server.getConnector().setProperty("address", "127.0.0.1");
        var app = server.addContext("", dir.toString());
        var gateway = new McpGateway(ProMarkerReadTools.catalog(), (a,t) -> member.get(), events::add);
        issuer = new TestIssuer();
        token = issuer.issue(c -> {});
        var metadata = new McpResourceMetadata(TestIssuer.AUDIENCE, TestIssuer.ISSUER);
        Tomcat.addServlet(app, "metadata", metadata);
        app.addServletMappingDecoded(metadata.path(), "metadata");
        var servlet = new McpServlet(gateway, metadata, Set.of("https://client.example"), issuer.verifier,
            (ip, actor) -> {
                if (unavailable.get()) throw new IllegalStateException();
                return actor != null && limited.get() ? 12 : 0;
            }, () -> { if (auditDown.get()) throw new IllegalStateException(); });
        Tomcat.addServlet(app, "mcp", servlet);
        app.addServletMappingDecoded("/mcp", "mcp");
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getConnector().getLocalPort() + "/mcp");
    }

    @AfterEach void stop() throws Exception {
        server.stop();
        server.destroy();
    }

    HttpResponse<String> post(String bearer, String message, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(message));
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (headers.length > 0) builder.headers(headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void challengeAdvertisesTheConfiguredResource() throws Exception {
        var response = post(null, "{}");
        assertEquals(401, response.statusCode());
        assertEquals("Bearer resource_metadata=\"https://mirel.example/.well-known/oauth-protected-resource/mcp\", scope=\"promarker:read\"",
            response.headers().firstValue("WWW-Authenticate").orElseThrow());
        var uri = endpoint.resolve("/.well-known/oauth-protected-resource/mcp");
        var metadata = client.send(HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, metadata.statusCode());
        assertTrue(metadata.body().contains(TestIssuer.ISSUER));
    }

    @Test void checksBeforeDispatch() throws Exception {
        String list = """
            {"jsonrpc":"2.0","id":1,"method":"tools/list"}
            """;
        assertEquals(401, post(null, list, "Cookie", "SESSION=guest").statusCode());
        assertEquals(401, post("wrong", list).statusCode());
        assertEquals(403, post(token, list, "Origin", "https://outside.example").statusCode());
        assertEquals(400, post(token, list, "MCP-Protocol-Version", "unknown").statusCode());
        assertEquals(413, post(token, "x".repeat(65537)).statusCode());
        limited.set(true);
        var throttled = post(token, list);
        assertEquals(429, throttled.statusCode());
        assertEquals("12", throttled.headers().firstValue("Retry-After").orElseThrow());
        unavailable.set(true);
        assertEquals(503, post(token, list).statusCode());
        unavailable.set(false);
        auditDown.set(true);
        assertEquals(503, post(null, list).statusCode());
        auditDown.set(false);
        assertTrue(events.isEmpty());
        limited.set(false);
        assertTrue(post(token, list, "Origin", "https://client.example").body().contains("promarker_search"));
        member.set(false);
        String denied = post(token, """
            {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"promarker_search"}}
            """).body();
        assertTrue(denied.contains("-32602"), denied);
        assertFalse(denied.contains("hello-world"));
        assertEquals("denied", events.getLast().outcome());
        assertEquals(405, client.send(HttpRequest.newBuilder(endpoint).GET().build(),
            HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @Test void signedAccessAndTenantMembershipAreRechecked() throws Exception {
        String ping = """
            {"jsonrpc":"2.0","id":1,"method":"ping"}
            """;
        assertEquals(200, post(token, ping).statusCode());
        for (String bad : List.of(
                issuer.issue(c -> c.issuer("https://other.example")),
                issuer.issue(c -> c.audience("web")),
                issuer.issue(c -> c.expirationTime(Date.from(Instant.EPOCH))),
                issuer.issue(c -> c.expirationTime(null)),
                issuer.issue(c -> c.claim("tenant_id", "other")),
                issuer.issue(c -> c.claim("client_id", "other")),
                new TestIssuer().issue(c -> {}))) {
            assertEquals(401, post(bad, ping).statusCode());
        }
        issuer.row.setRoleInTenant("GUEST");
        assertEquals(401, post(token, ping).statusCode());
        issuer.row.setRoleInTenant("MEMBER");
        issuer.row.setLeftAt(Instant.now());
        assertEquals(401, post(token, ping).statusCode());
        issuer.row.setLeftAt(null);
        issuer.active = false;
        assertEquals(401, post(token, ping).statusCode());
    }

    @Test @EnabledIfEnvironmentVariable(named="MCP_TEST_PYTHON", matches=".+")
    void pythonSdk() throws Exception {
        var command = new ProcessBuilder(System.getenv("MCP_TEST_PYTHON"), "-I",
            "../tools/mcp/check_read_tools.py", endpoint.toString()).inheritIO();
        command.environment().put("MIREL_MCP_TEST_TOKEN", token);
        var process = command.start();
        try {
            assertTrue(process.waitFor(40, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            assertTrue(events.stream().anyMatch(e -> e.operation().equals("promarker_describe")
                && e.outcome().equals("success")));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
