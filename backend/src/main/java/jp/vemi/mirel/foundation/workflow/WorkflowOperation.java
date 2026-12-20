package jp.vemi.mirel.foundation.workflow;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import java.util.Map;

/** A registered handler owns its permissions, immutable target and durable execution receipt. */
public interface WorkflowOperation {
    String operation();

    /** Only exposed to delegated policy administrators. Null selection is a read. */
    default String policy(Actor actor, String expected, String selected) {
        throw new Invalid("公開方法の管理が委任されていません");
    }

    Target inspect(String tenant, String applicant, ResourceRef resource);

    record Execution(
            String tenant,
            String applicant,
            String caseId,
            String executionId,
            String operation,
            Target target,
            Map<String, String> answers) {}

    record Outcome(Job job, String detail) {}

    Outcome execute(Execution request);

    Outcome query(Execution request);

    default Map<String, Map<String, String>> changes(
            String tenant, String viewer, ResourceRef resource) {
        return Map.of();
    }
}
