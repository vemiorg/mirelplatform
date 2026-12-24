package jp.vemi.mirel.apps.mste.application.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.Map;
import jp.vemi.framework.util.SanitizeUtil;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.Principal;
import jp.vemi.mirel.apps.mste.mcp.DraftRegistry;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import java.util.concurrent.*;
import jp.vemi.mirel.foundation.feature.TenantContext;
import jp.vemi.mirel.foundation.web.api.dto.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "promarker.authoring.enabled", havingValue = "true")
@PreAuthorize("hasRole('ADMIN')")
public class DraftPreviewController {
    private static final Logger LOG = LoggerFactory.getLogger(DraftPreviewController.class);
    private static final int LIMIT = jp.vemi.mirel.apps.mste.mcp.DraftWorker.REQUEST_LIMIT;
    private final Semaphore slots = new Semaphore(2);
    private final ObjectMapper json;
    @Autowired(required = false)
    private DraftRegistry registry;

    public DraftPreviewController(ObjectMapper json) {
        this.json = json;
    }

    @PostMapping(value = "/apps/mste/authoring/preview", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> preview(HttpServletRequest request, Principal principal) throws IOException {
        return run(request, principal, null);
    }

    @PostMapping(value = "/apps/mste/authoring/drafts", consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> submit(HttpServletRequest request, Principal principal,
            @RequestHeader("X-Tenant-ID") String tenant, @RequestHeader("X-ProMarker-Source") String source,
            @RequestHeader("X-ProMarker-Serial") String serial, @RequestHeader("X-ProMarker-Request") String digest,
            @RequestHeader("X-ProMarker-Output") String output) throws IOException {
        if (registry == null) return error(404, "disabled");
        try {
            var item = new DraftRegistry.Submission(new Owner(principal.getName(), tenant), source, serial, digest, output);
            if (!registry.allowed(item)) return error(403, "forbidden");
            return run(request, principal, item);
        } catch (IllegalArgumentException e) {
            return error(400, "invalid_submission");
        }
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> run(HttpServletRequest request, Principal principal,
            DraftRegistry.Submission item) throws IOException {
        if (request.getContentLengthLong() > LIMIT) return error(413, "too_large");
        if (!slots.tryAcquire()) return error(429, "busy");
        String outcome = "failed";
        try {
            byte[] raw = request.getInputStream().readNBytes(LIMIT + 1);
            if (raw.length > LIMIT) return error(413, "too_large");
            // No parsing of draft YAML or templates in the application process.
            var result = json.readTree(execute(raw));
            if (result == null || !result.isObject()) return error(503, "worker_unavailable");
            if (result.has("error")) {
                outcome = "rejected";
                var response = new ApiResponse<Map<String, Object>>();
                response.setData(payload(result));
                response.addError(result.path("error").asText());
                return ResponseEntity.unprocessableEntity().cacheControl(CacheControl.noStore()).body(response);
            }
            if (!"draft".equals(result.path("mode").asText()) || !result.path("outputs").isObject())
                return error(503, "worker_unavailable");
            if (item != null) {
                try {
                    result = registry.submit(item, raw, result);
                } catch (DraftRegistry.Conflict e) {
                    outcome = "conflict";
                    return error(409, "draft_conflict");
                } catch (AccessDeniedException e) {
                    return error(403, "forbidden");
                } catch (Exception e) {
                    return error(503, "registration_unavailable");
                }
            }
            outcome = "success";
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(payload(result)));
        } catch (TimeoutException e) {
            return error(504, "worker_timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(503, "worker_unavailable");
        } catch (ExecutionException | IOException e) {
            return error(503, "worker_unavailable");
        } finally {
            slots.release();
            LOG.info("ProMarker draft operation={} tenant={} actor={} outcome={}",
                item == null ? "preview" : "submit",
                SanitizeUtil.forLog(item == null ? TenantContext.getTenantId() : item.owner().tenant()),
                SanitizeUtil.forLog(principal.getName()), outcome);
        }
    }

    // Spring Boot 4's MVC JSON mapper may be Jackson 3, while the isolated worker uses Jackson 2.
    // A plain JSON-compatible map keeps the HTTP contract independent of either tree implementation.
    private Map<String, Object> payload(JsonNode result) {
        return json.convertValue(result, new TypeReference<Map<String, Object>>() {});
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> error(int status, String code) {
        var result = new ApiResponse<Map<String, Object>>();
        result.addError(code);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(result);
    }

    // Fixed server-owned image, no host mounts, inherited application secrets or fallback to in-process rendering.
    byte[] execute(byte[] raw) throws IOException, InterruptedException, ExecutionException, TimeoutException {
        var command = new ProcessBuilder("/usr/bin/podman", "run", "--rm", "--pull=never", "-i",
            "--network=none", "--read-only", "--read-only-tmpfs=false", "--cap-drop=all",
            "--security-opt=no-new-privileges", "--user=65532:65532", "--pids-limit=48",
            "--memory=256m", "--cpus=1", "--timeout=10", "--log-driver=none", "--http-proxy=false",
            "localhost/promarker-draft:1");
        command.environment().keySet().retainAll(java.util.Set.of("HOME","PATH","XDG_RUNTIME_DIR","DBUS_SESSION_BUS_ADDRESS"));
        var process = command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        var exchange = new FutureTask<byte[]>(() -> {
            try (var stdin = process.getOutputStream()) {
                stdin.write(raw);
            }
            try (var stdout = process.getInputStream()) {
                byte[] bytes = stdout.readNBytes(8 * 1024 * 1024 + 1);
                if (bytes.length > 8 * 1024 * 1024 || process.waitFor() != 0) throw new IOException();
                return bytes;
            }
        });
        Thread.startVirtualThread(exchange);
        try {
            return exchange.get(15, TimeUnit.SECONDS);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            exchange.cancel(true);
        }
    }
}
