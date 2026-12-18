package jp.vemi.mirel.foundation.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.*;

/** Unregistered until a resource-server policy is supplied. No browser or guest fallback. */
public final class McpServlet extends HttpServlet {
    private final HttpServletStatelessServerTransport transport;
    private final Set<String> origins;
    private final McpResourceMetadata metadata;
    private final Function<String, Optional<McpGateway.Actor>> authenticate;
    private final Predicate<McpGateway.Actor> admit;
    private static final String ACTOR = McpServlet.class.getName() + ".actor";

    /** authenticate must verify issuer, audience, expiration, revocation and current tenant membership. */
    public McpServlet(McpGateway gateway, McpResourceMetadata metadata, Set<String> origins,
                      Function<String, Optional<McpGateway.Actor>> authenticate,
                      Predicate<McpGateway.Actor> admit) {
        this.metadata = Objects.requireNonNull(metadata);
        this.origins = Set.copyOf(origins);
        this.authenticate = Objects.requireNonNull(authenticate);
        this.admit = Objects.requireNonNull(admit);
        var mapper = new JacksonMcpJsonMapper(new ObjectMapper());
        transport = HttpServletStatelessServerTransport.builder().messageEndpoint("/mcp")
            .jsonMapper(mapper)
            .contextExtractor(req -> McpTransportContext.create(Map.of("actor", req.getAttribute(ACTOR))))
            .build();
        transport.setMcpHandler(new McpProtocol(gateway, mapper));
    }

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse res) throws IOException, ServletException {
        res.setHeader("Cache-Control", "no-store");
        var origin = Collections.list(req.getHeaders("Origin"));
        if (origin.size() > 1 || (!origin.isEmpty() && !origins.contains(origin.getFirst()))) {
            res.setStatus(403);
            return;
        }
        if (!"POST".equals(req.getMethod())) {
            res.setHeader("Allow", "POST");
            res.setStatus(405);
            return;
        }
        var auth = Collections.list(req.getHeaders("Authorization"));
        Optional<McpGateway.Actor> actor = Optional.empty();
        try {
            if (auth.size() == 1 && auth.getFirst().matches("(?i)Bearer [^\\s,]+")) {
                actor = authenticate.apply(auth.getFirst().substring(7));
            }
            if (actor.isEmpty()) {
                res.setHeader("WWW-Authenticate", metadata.challenge());
                res.setStatus(401);
                return;
            }
            if (!admit.test(actor.get())) {
                res.setStatus(429);
                return;
            }
        } catch (RuntimeException unavailable) {
            res.setStatus(503);
            return;
        }
        var versions = Collections.list(req.getHeaders("MCP-Protocol-Version"));
        if (versions.size() > 1 || (!versions.isEmpty() && !McpProtocol.VERSION.equals(versions.getFirst()))) {
            res.setStatus(400);
            return;
        }
        if (req.getContentType() == null ||
                !"application/json".equalsIgnoreCase(req.getContentType().split(";", 2)[0].trim())) {
            res.setStatus(415);
            return;
        }
        // Restrict this pilot to fixed-length bodies before the SDK buffers the JSON.
        if (req.getContentLengthLong() < 0 || req.getContentLengthLong() > 65536) {
            res.setStatus(req.getContentLengthLong() < 0 ? 411 : 413);
            return;
        }
        req.setCharacterEncoding(StandardCharsets.UTF_8.name());
        req.setAttribute(ACTOR, actor.get());
        try {
            transport.service(req, res);
        } finally {
            req.removeAttribute(ACTOR);
        }
    }

    @Override public void destroy() {
        transport.destroy();
        super.destroy();
    }
}
