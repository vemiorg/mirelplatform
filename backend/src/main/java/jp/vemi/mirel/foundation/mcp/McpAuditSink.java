package jp.vemi.mirel.foundation.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.function.Consumer;
import jp.vemi.mirel.foundation.abst.dao.entity.AuditLog;
import jp.vemi.mirel.foundation.abst.dao.repository.AuditLogRepository;

/** Explicit allowlist. Event never receives the token, request body or response. */
public final class McpAuditSink implements Consumer<McpGateway.Event> {
    private final AuditLogRepository repository;
    private final ObjectMapper mapper = new ObjectMapper();

    public McpAuditSink(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Override public void accept(McpGateway.Event event) {
        var row = new AuditLog();
        row.setTenantId(event.tenant());
        row.setUserId(event.subject());
        row.setEventType("MCP_TOOL");
        row.setResourceType("MCP");
        row.setResourceId(event.operation());
        try {
            row.setMetadata(mapper.writeValueAsString(Map.of(
                "requestId", event.requestId().toString(), "clientId", event.client(),
                "outcome", event.outcome(), "durationNanos", event.nanos())));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize MCP audit event", e);
        }
        repository.saveAndFlush(row);
    }
}
