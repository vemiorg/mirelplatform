package jp.vemi.mirel.foundation.mcp;

import java.security.Principal;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;
import jp.vemi.mirel.foundation.abst.dao.repository.AuditLogRepository;
import jp.vemi.mirel.foundation.mcp.McpGateway.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

/** No OAuth client impersonation. Web grants are resolved independently for the current tenant member. */
@RestController
@ConditionalOnProperty(name={"mirel.mcp.enabled","promarker.authoring.catalog","promarker.web.catalog"},havingValue="true")
@RequestMapping("/apps/mste/catalog")
public class WebCatalogController {
    private final McpIdentity identity;
    private final McpGateway gateway;
    private final McpRateLimit limits;
    private final Set<String> scopes;

    public WebCatalogController(McpIdentity identity, McpDatabase store, McpResourceMetadata metadata,
            AuditLogRepository audit, StringRedisTemplate redis, Environment env) {
        this.identity = identity;
        scopes = Set.copyOf(metadata.scopes());
        var catalog = PublishedStencils.web(store.db,scopes.contains(McpResourceMetadata.GENERATE));
        // The explorer needs every visible id/serial pair. Do not load or expose template bodies here.
        var tools = new ArrayList<>(catalog.catalog());
        tools.add(new Tool("promarker_index",McpResourceMetadata.READ,"List Web revisions",Map.of(),
            (actor,args) -> Map.of("stencils",store.db.query("""
                select stencil_id, serial from promarker_web_visible
                where tenant_id=? and subject_id=? and client_id='web' order by stencil_id, serial desc
                """,(rs,n) -> Map.of("id",rs.getString(1),"serial",rs.getString(2)),actor.tenant(),actor.subject()))));
        gateway = new McpGateway(tools,catalog::permitted,new McpAuditSink(audit));
        limits = new McpRateLimit(redis,env.getRequiredProperty("mirel.mcp.namespace"),
            env.getProperty("mirel.mcp.limit.peer",Integer.class,60),
            env.getProperty("mirel.mcp.limit.tenant",Integer.class,30),
            env.getProperty("mirel.mcp.limit.subject",Integer.class,15),
            env.getProperty("mirel.mcp.limit.client",Integer.class,10),60);
    }

    @PostMapping("/{op:index|search|describe|preview|generate}")
    public ResponseEntity<?> call(@RequestHeader("Authorization") String token,@RequestHeader("X-Tenant-ID") String tenant,
            Principal principal, @PathVariable String op, HttpServletRequest request) {
        var response = new HttpHeaders();
        response.setCacheControl(CacheControl.noStore());
        try {
            if (!token.startsWith("Bearer ") || principal == null) throw new AccessDeniedException("web login required");
            var owner = new Owner(identity.subject(token.substring(7)),tenant);
            if (!principal.getName().equals(owner.subject()) || !identity.allowed(owner))
                throw new AccessDeniedException("unavailable");
            var actor = new Actor(owner.subject(),tenant,"web",scopes);
            if (limits.retryAfter(request.getRemoteAddr(),null)>0 || limits.retryAfter(null,actor)>0)
                return ResponseEntity.status(429).headers(response).build();
            byte[] bytes = request.getInputStream().readNBytes(65537);
            if (bytes.length>65536) return ResponseEntity.status(413).headers(response).build();
            var args = StructuredWeb.mapper().readValue(bytes,Map.class);
            if (args == null || args.containsKey("bindings")) return ResponseEntity.badRequest().headers(response).build();
            return ResponseEntity.ok().headers(response).body(gateway.call(actor,"promarker_"+op,args));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(403).headers(response).build();
        } catch (Rejected e) {
            if ("denied".equals(e.getMessage()) && Set.of("search","index").contains(op))
                return ResponseEntity.ok().headers(response).body(Map.of("stencils",List.of()));
            if (Set.of("invalid_inputs","unsupported_inputs","invalid").contains(e.getMessage()))
                return ResponseEntity.unprocessableEntity().headers(response).body(e.body());
            return ResponseEntity.status("failed".equals(e.getMessage()) ? 503 : 403).headers(response).build();
        } catch (IllegalArgumentException | java.io.IOException e) {
            return ResponseEntity.badRequest().headers(response).build();
        } catch (RuntimeException e) {
            return ResponseEntity.status(503).headers(response).build();
        }
    }
}
