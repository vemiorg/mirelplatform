package jp.vemi.mirel.foundation.mcp;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import jp.vemi.mirel.apps.mste.mcp.PublishedStencils;

/** Companion HTTP routes use precisely the MCP bearer, rate limits, audit and publication checks. */
final class StructuredWeb {
    static final String PREFIX = "/apps/mste/api/structured/";
    static final List<String> OPERATIONS = List.of("describe","validate","preview","generate","uploads");
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final int UPLOAD_LIMIT = 8 * 1024 * 1024;
    private final PublishedStencils stencils;
    private final McpGateway gateway;

    StructuredWeb(PublishedStencils stencils, McpGateway gateway) {
        this.stencils = stencils;
        this.gateway = gateway;
    }

    static ObjectMapper mapper() {
        return new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).maxNumberLength(128).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    private static final ObjectMapper JSON = mapper();

    void handle(HttpServletRequest req, HttpServletResponse res, McpGateway.Actor actor) throws IOException {
        String op = req.getServletPath().substring(PREFIX.length());
        boolean upload = "uploads".equals(op);
        String mime = upload ? XLSX : "application/json";
        if (!OPERATIONS.contains(op)) { res.setStatus(404); return; }
        if (req.getContentType() == null || !mime.equalsIgnoreCase(req.getContentType().split(";",2)[0].trim())) {
            res.setStatus(415);
            return;
        }
        int limit = upload ? UPLOAD_LIMIT : 65536;
        if (req.getContentLengthLong() < 0 || req.getContentLengthLong() > limit) {
            res.setStatus(req.getContentLengthLong() < 0 ? 411 : 413);
            return;
        }
        res.setContentType("application/json");
        Map<String,Object> body;
        try {
            byte[] bytes = req.getInputStream().readNBytes(limit + 1);
            if (bytes.length != req.getContentLengthLong()) { res.setStatus(400); return; }
            if (upload) {
                body = gateway.audited(actor, "promarker_upload", () -> {
                    try {
                        byte[] metadata = Base64.getUrlDecoder().decode(req.getHeader("X-ProMarker-Input"));
                        var args = JSON.readValue(metadata, new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
                        if (!args.keySet().equals(Set.of("id","serial","pin","mapping"))
                                || !args.values().stream().allMatch(v -> v instanceof String s && s.length() <= 256))
                            throw McpGateway.Rejected.invalidInputs();
                        return stencils.upload(actor, args, req.getHeader("X-Content-SHA256"), bytes);
                    } catch (IOException | IllegalArgumentException | NullPointerException invalid) {
                        throw McpGateway.Rejected.invalidInputs();
                    }
                });
                res.setStatus(201);
            } else {
                var root = JSON.readTree(bytes);
                if (root == null || root.size() != 1 || !root.path("content").isObject()) {
                    res.setStatus(400);
                    return;
                }
                var args = JSON.convertValue(root.get("content"), new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
                if (args.containsKey("id") || args.containsKey("serial")) throw McpGateway.Rejected.invalidInputs();
                args.put("id", args.remove("stencilCanonicalName"));
                args.put("serial", args.remove("serialNo"));
                body = Map.of("data",gateway.call(actor, "promarker_" + op, args), "errors",List.of());
            }
        } catch (McpGateway.Rejected error) {
            if (!Set.of("invalid_inputs","unsupported_inputs").contains(error.getMessage())) {
                res.setStatus(403);
                return;
            }
            res.setStatus(422);
            body = Map.of("data", error.body(), "errors", List.of(error.getMessage()));
        } catch (JsonProcessingException invalid) {
            res.setStatus(400);
            return;
        } catch (RuntimeException failure) {
            res.setStatus(503);
            return;
        }
        JSON.writeValue(res.getOutputStream(),body);
    }
}
