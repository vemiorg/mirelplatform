package jp.vemi.mirel.foundation.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCNotification;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse.JSONRPCError;
import java.util.*;
import reactor.core.publisher.Mono;

/** The catalog is resolved against the authenticated actor on each request. */
record McpProtocol(McpGateway gateway, McpJsonMapper mapper) implements McpStatelessServerHandler {
    static final String VERSION = "2025-11-25";

    @Override
    public Mono<Void> handleNotification(McpTransportContext context, JSONRPCNotification notification) {
        return Mono.empty();
    }

    @Override
    public Mono<JSONRPCResponse> handleRequest(McpTransportContext context, JSONRPCRequest req) {
        return Mono.fromSupplier(() -> dispatch((McpGateway.Actor) context.get("actor"), req));
    }

    private JSONRPCResponse dispatch(McpGateway.Actor actor, JSONRPCRequest req) {
        if (!"2.0".equals(req.jsonrpc()) || req.method() == null || req.id() == null) {
            return error(req, -32600, "Invalid request");
        }
        try {
            return switch (req.method()) {
                case "initialize" -> success(req, Map.of("protocolVersion", VERSION,
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "mirel", "version", "0.1.0")));
                case "ping" -> success(req, Map.of());
                case "tools/list" -> success(req, Map.of("tools", gateway.list(actor)));
                case "tools/call" -> {
                    if (!(req.params() instanceof Map<?, ?> params)
                            || !(params.get("name") instanceof String name)
                            || (params.containsKey("arguments") && !(params.get("arguments") instanceof Map))) {
                        yield error(req, -32602, "Invalid tool parameters");
                    }
                    var args = params.get("arguments") instanceof Map<?, ?> values ? values : Map.of();
                    var output = gateway.call(actor, name, args);
                    yield success(req, Map.of("structuredContent", output, "isError", false,
                        "content", List.of(Map.of("type", "text", "text", mapper.writeValueAsString(output)))));
                }
                default -> error(req, -32601, "Method not found");
            };
        } catch (McpGateway.Rejected rejected) {
            return switch (rejected.getMessage()) {
                case "invalid", "denied" -> error(req, -32602, "Unknown tool or invalid arguments");
                case "invalid_inputs", "unsupported_inputs" -> success(req, Map.of("isError", true,
                    "structuredContent", Map.of("valid", false, "error", rejected.getMessage(), "errors", rejected.errors()),
                    "content", List.of(Map.of("type", "text", "text", rejected.getMessage()))));
                default -> success(req, Map.of("isError", true, "content",
                    List.of(Map.of("type", "text", "text", "Tool result unavailable"))));
            };
        } catch (Exception failure) {
            return error(req, -32603, "Internal error");
        }
    }

    private JSONRPCResponse success(JSONRPCRequest req, Object result) {
        return new JSONRPCResponse("2.0", req.id(), result, null);
    }

    private JSONRPCResponse error(JSONRPCRequest req, int code, String message) {
        return new JSONRPCResponse("2.0", req.id(), null, new JSONRPCError(code, message, null));
    }
}
