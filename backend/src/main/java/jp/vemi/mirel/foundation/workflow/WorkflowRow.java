package jp.vemi.mirel.foundation.workflow;

import jakarta.persistence.*;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.*;

@Entity
@Table(
        name = "mir_workflow",
        indexes = {
            @Index(name = "ix_wf_tenant_kind", columnList = "tenant_id,kind"),
            @Index(name = "ix_wf_dispatch", columnList = "dispatch,modified")
        })
class WorkflowRow {
    @Id
    @Column(length = 220)
    String id;

    @Column(name = "tenant_id", nullable = false, length = 36)
    String tenant;

    @Column(nullable = false, length = 16)
    String kind;

    @Column(nullable = false, length = 120)
    String ref;

    @Version Long revision;

    @Column(nullable = false, columnDefinition = "text")
    String payload;

    @Column(length = 16)
    String dispatch;

    Instant modified;

    protected WorkflowRow() {}

    WorkflowRow(String tenant, String kind, String ref) {
        this.id = key(tenant, kind, ref);
        this.tenant = tenant;
        this.kind = kind;
        this.ref = ref;
    }

    static String key(String tenant, String kind, String ref) {
        return tenant.length() + ":" + tenant + ":" + kind + ":" + ref;
    }
}

interface WorkflowRepository extends JpaRepository<WorkflowRow, String> {
    List<WorkflowRow> findByTenantAndKindOrderByModifiedDesc(String tenant, String kind);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from WorkflowRow r where r.id=?1")
    Optional<WorkflowRow> lock(String id);

    List<WorkflowRow> findTop20ByDispatchOrderByModified(String dispatch);

    List<WorkflowRow> findTop20ByDispatchAndModifiedBeforeOrderByModified(
            String dispatch, Instant cutoff);
}
