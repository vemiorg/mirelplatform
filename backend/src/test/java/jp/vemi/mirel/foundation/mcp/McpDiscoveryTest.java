package jp.vemi.mirel.foundation.mcp;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;

class McpDiscoveryTest {
    @Test void canonicalMetadataIsIndependentOfForwardedHeaders() throws Exception {
        var metadata = new McpResourceMetadata("https://app.example/mipla2/mcp", "https://login.example");
        var req = new MockHttpServletRequest("GET", metadata.path());
        req.addHeader("X-Forwarded-Host", "outside.example");
        var res = new MockHttpServletResponse();
        metadata.service(req, res);
        assertEquals(200, res.getStatus());
        assertTrue(res.getContentAsString().contains("https://app.example/mipla2/mcp"));
        assertFalse(res.getContentAsString().contains("outside.example"));
        assertEquals("/.well-known/oauth-protected-resource/mipla2/mcp", metadata.path());
        assertEquals("Bearer resource_metadata=\"https://app.example" + metadata.path()
            + "\", scope=\"promarker:read\"", metadata.challenge());
    }

    @Test void rejectAmbiguousResourceAndIssuer() {
        for (var uri : List.of("http://app.example/mcp", "https://app.example/mcp?a=b",
                "https://user@app.example/mcp", "https://app.example/../mcp", "https://app.example/mcp#test")) {
            assertThrows(IllegalArgumentException.class, () -> new McpResourceMetadata(uri, "https://as.example"));
            assertThrows(IllegalArgumentException.class, () -> new McpResourceMetadata("https://app.example/mcp", uri));
        }
    }
}
