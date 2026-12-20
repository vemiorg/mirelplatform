package jp.vemi.mirel.apps.mste.mcp;

import static jp.vemi.mirel.foundation.workflow.Workflow.*;

import jp.vemi.mirel.foundation.mcp.DraftReviewController.Account;
import jp.vemi.mirel.foundation.mcp.McpIdentity;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import jp.vemi.mirel.foundation.workflow.*;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.*;

/** Web identities read their own scope. Only the delivery login can commit an approved resource. */
@Component
@ConditionalOnProperty(
        name = {"mirel.mcp.enabled", "promarker.review.enabled", "promarker.workflow.enabled"},
        havingValue = "true")
public class ProMarkerWorkflow implements WorkflowOperation {
    private final McpIdentity identity;
    private final Map<String, Account> reviewers = new HashMap<>();
    private final String url, login, password;

    public ProMarkerWorkflow(McpIdentity identity, Environment env) {
        this.identity = identity;
        url = env.getRequiredProperty("mirel.mcp.db.url");
        login = env.getRequiredProperty("promarker.workflow.login");
        password = env.getRequiredProperty("promarker.workflow.password");
        if (login.isBlank()
                || password.isBlank()
                || login.equals(env.getRequiredProperty("mirel.mcp.db.user")))
            throw new IllegalArgumentException("Separate workflow delivery login required");
        for (Account a :
                Binder.get(env)
                        .bind("promarker.review.accounts", Bindable.listOf(Account.class))
                        .get()) {
            if (login.equals(a.login()))
                throw new IllegalArgumentException("Delivery login must not be a reviewer");
            reviewers.put(a.subject(), a);
        }
    }

    @Override
    public String operation() {
        return "promarker.publish";
    }

    private Account authorized(Owner owner) {
        Account a = reviewers.get(owner.subject());
        if (a == null
                || !identity.allowed(owner)
                || identity.memberships()
                        .findByUserIdAndTenantId(owner.subject(), owner.tenant())
                        .filter(
                                m ->
                                        "OWNER".equals(m.getRoleInTenant())
                                                || "MANAGER".equals(m.getRoleInTenant()))
                        .isEmpty()
                || identity.users()
                        .findById(owner.subject())
                        .filter(
                                u ->
                                        u.getRoles() != null
                                                && Arrays.asList(u.getRoles().split("[|,]"))
                                                        .contains("ADMIN"))
                        .isEmpty()
                || identity.users()
                        .findById(owner.subject())
                        .flatMap(u -> identity.accounts().findById(u.getSystemUserId()))
                        .filter(u -> Boolean.TRUE.equals(u.getEmailVerified()))
                        .isEmpty()) throw new AccessDeniedException("review denied");
        return a;
    }

    SingleConnectionDataSource connection(String user, String pass) {
        var source = new SingleConnectionDataSource(url, user, pass, true);
        source.setSchema("mirel_mcp");
        return source;
    }

    private JdbcTemplate db(SingleConnectionDataSource connection, String expected) {
        var jdbc = new JdbcTemplate(connection);
        jdbc.setQueryTimeout(15);
        if (!expected.equals(jdbc.queryForObject("select session_user", String.class)))
            throw new AccessDeniedException("unexpected login");
        return jdbc;
    }

    private DraftReviews.Detail detail(String tenant, String user, ResourceRef p) {
        var actor = new Owner(user, tenant);
        var a = authorized(actor);
        try (var source = connection(a.login(), a.password())) {
            var reviews = new DraftReviews(db(source, a.login()), actor);
            if (reviews.destinations().stream()
                    .noneMatch(
                            d ->
                                    d.scope().equals(p.scope())
                                            && d.publisher()
                                            && "ON".equals(d.workflow())))
                throw new AccessDeniedException("scope denied");
            var d = reviews.detail(new DraftReviews.Target(p.scope(), p.id(), p.serial()));
            var entry = d.entry();
            if (!entry.pin().equals(p.pin())
                    || !entry.event().equals(p.event())
                    || !Objects.equals(entry.active(), p.active())
                    || Objects.equals(p.serial(), p.active()))
                throw new Invalid("対象版または公開先が変更されています。版管理から選択し直してください");
            return d;
        } catch (AccessDeniedException | Invalid ex) {
            throw ex;
        } catch (Exception ex) {
            throw new Invalid("対象版を検証できません。版管理で確認してください");
        }
    }

    @Override
    public Target inspect(String tenant, String applicant, ResourceRef p) {
        var entry = detail(tenant, applicant, p).entry();
        return new Target(p.id() + " / " + p.serial() + " → " + p.scope(), entry.author(), p);
    }

    @Override
    public Map<String, Map<String, String>> changes(String tenant, String viewer, ResourceRef p) {
        var actor = new Owner(viewer, tenant);
        var a = authorized(actor);
        try (var source = connection(a.login(), a.password())) {
            return new DraftReviews(db(source, a.login()), actor)
                    .submittedChanges(
                            new DraftReviews.Target(p.scope(), p.id(), p.serial()),
                            p.pin(),
                            p.active());
        } catch (AccessDeniedException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new Invalid("申請時の差分を取得できません");
        }
    }

    @Override
    public String policy(Actor actor, String expected, String selected) {
        try (var source = connection(login, password)) {
            return db(source, login)
                    .queryForObject(
                            "select workflow_policy(?,?,?,?)",
                            String.class,
                            actor.tenant(),
                            actor.id(),
                            expected,
                            selected);
        } catch (org.springframework.dao.DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql
                    && "P0001".equals(sql.getSQLState()))
                throw new Invalid("管理権限または現在の公開方法を確認してください");
            throw ex;
        }
    }

    private Outcome result(Execution r, JdbcTemplate jdbc) {
        Long event =
                jdbc.queryForObject(
                        "select workflow_result(?,?,?)",
                        Long.class,
                        r.tenant(),
                        UUID.fromString(r.caseId()),
                        UUID.fromString(r.executionId()));
        return event == null ? new Outcome(Job.FAILED, "公開履歴への反映なし") : success(event);
    }

    private Outcome success(long event) {
        return new Outcome(Job.SUCCEEDED, "公開しました。公開履歴 " + event);
    }

    @Override
    public Outcome query(Execution r) {
        try (var source = connection(login, password)) {
            return result(r, db(source, login));
        }
    }

    @Override
    public Outcome execute(Execution r) {
        if (!operation().equals(r.operation())) throw new Invalid("操作が一致しません");
        try (var source = connection(login, password)) {
            var jdbc = db(source, login);
            var prior = result(r, jdbc);
            if (prior.job() == Job.SUCCEEDED) return prior;
            ResourceRef p = r.target().resource();
            try {
                inspect(r.tenant(), r.applicant(), p);
            } catch (Invalid | AccessDeniedException ex) {
                return new Outcome(Job.FAILED, "公開先の権限・版・接続設定を確認してください");
            }
            try {
                return success(
                        jdbc.queryForObject(
                                "select workflow_publish(?,?,?,?,?,?,?,?,?,?,?)",
                                Long.class,
                                r.tenant(),
                                UUID.fromString(r.caseId()),
                                UUID.fromString(r.executionId()),
                                r.applicant(),
                                reviewers.get(r.applicant()).login(),
                                p.scope(),
                                p.id(),
                                p.serial(),
                                p.pin(),
                                p.active(),
                                Long.valueOf(p.event())));
            } catch (org.springframework.dao.DataAccessException ex) {
                if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql
                        && "P0001".equals(sql.getSQLState()))
                    return new Outcome(Job.FAILED, "公開先の権限・版・競合を確認してください");
                throw ex;
            }
        }
    }
}
