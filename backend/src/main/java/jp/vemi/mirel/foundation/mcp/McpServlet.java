package jp.vemi.mirel.foundation.mcp;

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
    public interface Limiter {
        /** Actor is null before authentication. Do not derive remote from untrusted forwarded headers. */
        long retryAfter(String remote, McpGateway.Actor actor);
    }
    private final StructuredWeb web;
    private final Limiter limiter;
    private final Runnable authenticationFailure;
    private static final String ACTOR = McpServlet.class.getName() + ".actor";

    /** authenticate must verify issuer, audience, expiration, revocation and current tenant membership. */
    public McpServlet(McpGateway gateway, McpResourceMetadata metadata, Set<String> origins,
                      Function<String, Optional<McpGateway.Actor>> authenticate,
                      Limiter limiter, Runnable authenticationFailure) {
        this(gateway, metadata, origins, authenticate, limiter, authenticationFailure, null);
    }

    McpServlet(McpGateway gateway, McpResourceMetadata metadata, Set<String> origins,
               Function<String, Optional<McpGateway.Actor>> authenticate,
               Limiter limiter, Runnable authenticationFailure, StructuredWeb web) {
        this.web = web;
        this.metadata = Objects.requireNonNull(metadata);
        this.origins = Set.copyOf(origins);
        this.authenticate = Objects.requireNonNull(authenticate);
        this.limiter = Objects.requireNonNull(limiter);
        this.authenticationFailure = Objects.requireNonNull(authenticationFailure);
        var mapper = new JacksonMcpJsonMapper(StructuredWeb.mapper());
        transport = HttpServletStatelessServerTransport.builder().messageEndpoint("/mcp").maxRequestSize(65536)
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
            if (throttled(req, res, null)) return;
            if (auth.size() == 1 && auth.getFirst().matches("(?i)Bearer [^\\s,]+")) {
                actor = authenticate.apply(auth.getFirst().substring(7));
            }
            if (actor.isEmpty()) {
                authenticationFailure.run();
                res.setHeader("WWW-Authenticate", metadata.challenge());
                res.setStatus(401);
                return;
            }
            if (throttled(req, res, actor.get())) return;
        } catch (RuntimeException unavailable) {
            res.setStatus(503);
            return;
        }
        if (web != null && req.getServletPath().startsWith(StructuredWeb.PREFIX)) {
            web.handle(req, res, actor.get());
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

    private boolean throttled(HttpServletRequest req, HttpServletResponse res, McpGateway.Actor actor) {
        long wait = limiter.retryAfter(req.getRemoteAddr(), actor);
        if (wait < 0) throw new IllegalStateException("Invalid rate limit");
        if (wait == 0) return false;
        res.setHeader("Retry-After", Long.toString(wait));
        res.setStatus(429);
        return true;
    }

    @Override public void destroy() {
        transport.destroy();
        super.destroy();
    }
}
