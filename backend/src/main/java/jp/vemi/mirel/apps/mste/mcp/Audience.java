package jp.vemi.mirel.apps.mste.mcp;

import java.time.Instant;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.access.AccessDeniedException;

/** Uses the human reviewer's dedicated database login. Web and OAuth grants never overlap. */
public record Audience(JdbcOperations db, Owner owner) {
    public enum Access { NONE, READ, GENERATE }
    public record Grant(String recipient, String client, Access access) {}
    public record Change(String scope, String recipient, String client, Access expected, Access requested, String event) {}
    public record Event(String event, String actor, String recipient, String client,
                        Access previous, Access requested, Instant at) {}
    public record Snapshot(List<Grant> grants, List<Event> history, String event) {}

    public List<String> scopes() {
        return db.queryForList("""
            select scope_id from promarker_managed where tenant_id=? and manager=? order by scope_id
            """, String.class, owner.tenant(), owner.subject());
    }

    private void check(String scope) {
        if (scope == null || !scopes().contains(scope)) throw new AccessDeniedException("scope denied");
    }

    public Snapshot read(String scope) {
        check(scope);
        var history = db.query("""
            select * from promarker_permissions_log where tenant_id=? and manager=? and scope_id=?
            order by event_id desc limit 50
            """, (rs,n) -> new Event(rs.getString("event_id"),rs.getString("actor"),rs.getString("recipient"),
                rs.getString("client_id"),Access.valueOf(rs.getString("previous_access")),
                Access.valueOf(rs.getString("new_access")),rs.getTimestamp("changed_at").toInstant()),
            owner.tenant(),owner.subject(),scope);
        var grants = db.query("""
            select * from promarker_permissions where tenant_id=? and manager=? and scope_id=?
            order by recipient,client_id nulls first
            """, (rs,n) -> new Grant(rs.getString("recipient"),rs.getString("client_id"),Access.valueOf(rs.getString("access"))),
            owner.tenant(),owner.subject(),scope);
        return new Snapshot(grants,history,history.isEmpty() ? "0" : history.getFirst().event());
    }

    public long change(Change change) {
        check(change.scope());
        if (change.expected()==null || change.requested()==null || change.event()==null ||
                change.recipient()==null || change.recipient().equals(owner.subject()))
            throw new AccessDeniedException("access denied");
        try {
            return db.queryForObject("select promarker_set_access(?,?,?,?,?,?,?,?)",Long.class,
                owner.subject(),owner.tenant(),change.scope(),change.recipient(),change.client(),
                change.expected().name(),change.requested().name(),Long.valueOf(change.event()));
        } catch (DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql) {
                if ("42501".equals(sql.getSQLState())) throw new AccessDeniedException("access denied");
                if (Set.of("P0001","23505","23503").contains(sql.getSQLState())) throw new DraftReviews.Conflict();
            }
            throw ex;
        }
    }
}
