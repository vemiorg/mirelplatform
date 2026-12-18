package jp.vemi.mirel.foundation.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.util.*;

/** RFC 9728. Both URLs come from trusted configuration, never the incoming Host header. */
public final class McpResourceMetadata extends HttpServlet {
    public static final String READ = "promarker:read";
    public static final String GENERATE = "promarker:generate";
    private final List<String> scopes;
    public List<String> scopes() { return scopes; }
    private final URI resource;
    private final String issuer;
    private final ObjectMapper mapper = new ObjectMapper();

    public McpResourceMetadata(String resource, String issuer) {
        this(resource, issuer, false);
    }

    public McpResourceMetadata(String resource, String issuer, boolean generation) {
        scopes = generation ? List.of(READ, GENERATE) : List.of(READ);
        this.resource = checked(resource);
        this.issuer = checked(issuer).toASCIIString();
        if (!this.resource.getPath().endsWith("/mcp")) throw new IllegalArgumentException("Expected /mcp");
    }

    static URI checked(String value) {
        var uri = URI.create(value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getQuery() != null || !uri.normalize().equals(uri) || uri.getPath().contains("/../")
                || !uri.getRawPath().equals(uri.getPath())
                || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                    && Set.of("127.0.0.1", "[::1]").contains(uri.getHost())))) {
            throw new IllegalArgumentException("Invalid OAuth URI");
        }
        return uri;
    }

    public String resource() { return resource.toASCIIString(); }
    public String issuer() { return issuer; }
    public String path() { return "/.well-known/oauth-protected-resource" + resource.getRawPath(); }

    public String challenge() {
        return "Bearer resource_metadata=\"" + resource.resolve(path()).toASCIIString() + "\", scope=\"" + READ + "\"";
    }

    @Override protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
        res.setContentType("application/json");
        mapper.writeValue(res.getOutputStream(), Map.of("resource", resource(),
            "authorization_servers", List.of(issuer), "bearer_methods_supported", List.of("header"),
            "scopes_supported", scopes));
    }
}
