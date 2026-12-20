package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

@Component
@RequiredArgsConstructor
class WorkflowStore {
    final WorkflowRepository rows;
    private final ObjectMapper mapper;

    <T> T read(WorkflowRow row, Class<T> type) {
        try {
            return mapper.readValue(row.payload, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("保存されたフローを読み取れません", ex);
        }
    }

    String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("保存できません", ex);
        }
    }

    Optional<WorkflowRow> find(String t, String kind, String id) {
        return rows.findById(WorkflowRow.key(t, kind, id));
    }

    WorkflowRow locked(String t, String kind, String id, long revision) {
        var r =
                rows.lock(WorkflowRow.key(t, kind, id))
                        .orElseGet(() -> new WorkflowRow(t, kind, id));
        require(
                Objects.equals(r.revision == null ? -1L : r.revision, revision),
                "他の操作で更新されました。一覧から開き直してください");
        return r;
    }

    WorkflowRow save(WorkflowRow row, Object value) {
        row.payload = json(value);
        row.modified = Instant.now();
        if (value instanceof WorkflowCase c) row.dispatch = c.job.name();
        return rows.saveAndFlush(row);
    }

    <T> Map<String, T> list(String tenant, String kind, Class<T> type) {
        Map<String, T> out = new LinkedHashMap<>();
        for (var row : rows.findByTenantAndKindOrderByModifiedDesc(tenant, kind))
            out.put(row.ref, read(row, type));
        return out;
    }
}
