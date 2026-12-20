package jp.vemi.mirel.foundation.workflow;

import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.*;

/** Snapshot values. A case never consults an edited definition to decide its next step. */
public final class Workflow {
    private Workflow() {}

    public enum Kind {
        SELF,
        CONFIRM,
        NOTICE,
        APPROVE
    }

    public enum Source {
        APPLICANT,
        OWNER,
        GROUP,
        ROLE,
        PRIMARY,
        CURRENT,
        ORGANIZATION,
        PERSON
    }

    public enum Status {
        PENDING,
        RETURNED,
        DENIED,
        CANCELLED,
        APPROVED
    }

    public enum Job {
        NONE,
        READY,
        RUNNING,
        SUCCEEDED,
        FAILED,
        UNKNOWN
    }

    public enum Action {
        SUBMIT,
        RESUBMIT,
        CONFIRM,
        APPROVE,
        RETURN,
        DENY,
        CANCEL,
        READ,
        RETRY,
        QUERY
    }

    public enum Required {
        OPTIONAL,
        ALWAYS,
        HIGH
    }

    public record Field(String key, String label, Required required) {}

    public record Step(
            String name,
            Kind kind,
            Source source,
            String ref,
            String title,
            boolean all,
            boolean highOnly) {}

    public record Flow(
            String name,
            String operation,
            List<Step> steps,
            List<Field> fields,
            boolean selfApproval,
            boolean checkOn,
            String checkLabel,
            boolean reauth) {}

    public record Assignment(
            String org, String name, String title, boolean primary, boolean approve) {}

    // Both bootstrap and tenant administration assign roles to the membership row.
    // A global user role must never grant access to a tenant.
    static boolean managerRole(String role) {
        return "OWNER".equals(role) || "MANAGER".equals(role) || "ADMIN".equals(role);
    }

    static boolean memberRole(String role) {
        return managerRole(role) || "MEMBER".equals(role) || "USER".equals(role);
    }

    public record Person(String id, String name, String role, List<Assignment> memberships) {
        boolean manager() {
            return managerRole(role);
        }

        boolean approver() {
            return manager() || memberships.stream().anyMatch(Assignment::approve);
        }
    }

    public record Actor(String tenant, String id, boolean manager) {}

    public record Choice(
            int index,
            List<String> people,
            Map<String, String> excluded,
            boolean skipped,
            String basis) {}

    /**
     * A versioned business object. The plugin must verify all references and concurrency tokens.
     */
    public record ResourceRef(
            String scope, String id, String serial, String pin, String active, String event) {}

    public record Target(String label, String owner, ResourceRef resource) {}

    public record Submission(
            String flowId,
            int version,
            String title,
            String current,
            boolean high,
            Map<String, String> answers,
            ResourceRef resource) {}

    public record Command(
            UUID requestId,
            Action action,
            String caseId,
            long revision,
            Submission submission,
            String comment,
            boolean checked,
            Integer notice,
            String code) {
        public Command withoutCode() {
            return new Command(
                    requestId,
                    action,
                    caseId,
                    revision,
                    submission,
                    comment,
                    checked,
                    notice,
                    null);
        }

        @Override
        public String toString() {
            return "WorkflowCommand[" + action + "," + requestId + "]";
        }
    }

    public record Event(
            Instant at,
            String actor,
            String message,
            int step,
            int round,
            String comment,
            String check,
            UUID requestId,
            String next,
            String target) {}

    public record Revision(int round, Submission input, Target target, List<Choice> route) {}

    public record Notice(int round, int step, String user, boolean read) {}

    public record Definition(String id, int version, Flow flow, Instant edited, String editor) {}

    public record Design(Flow draft, Definition live, Instant edited, String editor) {}

    public record Preset(String name, List<Step> steps) {}

    public record Change(String id, long revision, Flow flow, boolean publish) {}

    public record Group(String name, List<String> members) {}

    public record Context(Map<String, Person> people, Map<String, Group> groups) {}

    public record Problem(
            String applicant, String current, boolean high, int step, String reason) {}

    public record Preview(List<Choice> route, List<Problem> warnings) {}

    public static final class Invalid extends RuntimeException {
        public Invalid(String msg) {
            super(msg);
        }
    }

    static void require(boolean value, String message) {
        if (!value) throw new Invalid(message);
    }

    static void allow(boolean value) {
        if (!value) throw new AccessDeniedException("workflow");
    }

    static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max;
    }

    static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
