package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;

/** A session uses a dedicated login mapped to a single web reviewer. Never use the MCP pool. */
public record DraftReviews(JdbcOperations db, Owner owner) {
    public record Target(String scope, String id, String serial) {}
    public record Entry(Target target, String pin, String active, String event, String source, String author,
                        Instant submitted, String request, String output, boolean approved, boolean published,
                        boolean canApprove, boolean canPublish) {}
    public record Event(String operation, String serial, String actor, String evidence, Instant at) {}
    public record Detail(Entry entry, Map<String,String> current, Map<String,String> draft, List<Event> history) {
        @Override public String toString() { return "Detail[" + entry.target() + "]"; }
    }
    public record Live(String scope,String id,String serial) {}

    // Never infer a published version from a paginated list of candidate versions.
    public List<Live> live() {
        return db.query("""
            select distinct scope_id, stencil_id, active_serial from promarker_queue
            where tenant_id=? and subject_id=? and active_serial is not null
            """,(rs,i) -> new Live(rs.getString(1),rs.getString(2),rs.getString(3)),owner.tenant(),owner.subject());
    }

    public record Destination(String scope, String workflow, boolean publisher) {}
    public record Publication(Target target, String pin, String active, String event) {}
    public record Decision(Target target, String pin, String active, String event, String action, String evidence) {}
    public static final class Conflict extends RuntimeException {}

    private static final String QUEUE = "select * from promarker_queue where tenant_id=? and subject_id=? ";
    private static final RowMapper<Entry> MAP = (rs, i) -> {
        var key = new Target(rs.getString("scope_id"), rs.getString("stencil_id"), rs.getString("serial"));
        var approved = rs.getBoolean("approved");
        var published = rs.getBoolean("published");
        var author = rs.getString("submitted_by");
        return new Entry(key, rs.getString("revision_sha256"), rs.getString("active_serial"),
            rs.getString("last_event"), rs.getString("source_ref"), author, rs.getTimestamp("submitted_at").toInstant(),
            rs.getString("request_sha256"), rs.getString("output_sha256"), approved, published,
            !approved && rs.getBoolean("can_approve") && !author.equals(rs.getString("subject_id")),
            approved && !published && rs.getBoolean("can_publish"));
    };

    public List<Entry> list(int page) {
        if (page < 0 || page > 1000000) throw new IllegalArgumentException();
        return db.query(QUEUE + "order by submitted_at desc, scope_id, stencil_id, serial limit 30 offset ?",
            MAP, owner.tenant(), owner.subject(), page * 30);
    }

    private Entry entry(Target key) {
        if (key == null) throw new IllegalArgumentException();
        return db.query(QUEUE + "and scope_id=? and stencil_id=? and serial=?", MAP, owner.tenant(),
            owner.subject(), key.scope(), key.id(), key.serial()).stream().findFirst()
            .orElseThrow(() -> new AccessDeniedException("unavailable"));
    }

    public Detail detail(Target key) throws Exception {
        var e = entry(key);
        var draft = files(key, e.pin());
        var current = e.active() == null ? Map.<String,String>of() :
            files(new Target(key.scope(), key.id(), e.active()), null);
        var events = db.query("""
            select * from promarker_review_log where tenant_id=? and subject_id=? and scope_id=? and stencil_id=?
            order by event_id desc limit 50
            """, (rs,i) -> new Event(rs.getString("operation"), rs.getString("serial"), rs.getString("actor"),
                rs.getString("evidence"), rs.getTimestamp("recorded_at").toInstant()),
            owner.tenant(), owner.subject(), key.scope(), key.id());
        if (!entry(key).equals(e)) throw new Conflict();
        return new Detail(e, current, draft, events);
    }

    /** Re-read the two immutable versions recorded at submission, even after publication. */
    Map<String, Map<String,String>> submittedChanges(Target key, String pin, String baseline) throws Exception {
        if (!entry(key).pin().equals(pin)) throw new Conflict();
        var before = baseline == null ? Map.<String,String>of()
            : files(new Target(key.scope(), key.id(), baseline), null);
        return Map.of("before", before, "after", files(key, pin));
    }

    private Map<String,String> files(Target key, String expected) throws Exception {
        var row = db.queryForMap("select revision_sha256,source_files from promarker_review(?,?,?,?)",
            owner.tenant(), key.scope(), key.id(), key.serial());
        TreeMap<String,byte[]> files = new ObjectMapper().readValue((byte[]) row.get("source_files"), new TypeReference<>() {});
        String pin = StencilArchive.fingerprint(files);
        if (!pin.equals(row.get("revision_sha256")) || (expected != null && !pin.equals(expected))) throw new Conflict();
        var text = new TreeMap<String,String>();
        for (var file : files.entrySet())
            text.put(file.getKey(), StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.getValue())).toString());
        return text;
    }

    public List<Destination> destinations() {
        return db.query("""
            select scope_id, workflow, can_publish from promarker_destinations
            where tenant_id=? and subject_id=? order by scope_id
            """, (rs,i) -> new Destination(rs.getString(1),rs.getString(2),rs.getBoolean(3)),
            owner.tenant(),owner.subject());
    }

    public long publish(Publication request) throws Exception {
        if (request == null || request.target() == null) throw new IllegalArgumentException();
        var key = request.target();
        var e = entry(key);
        if (destinations().stream().noneMatch(d -> d.scope().equals(key.scope()) && d.publisher()
                && "OFF".equals(d.workflow()))) throw new AccessDeniedException("publication denied");
        if (!e.pin().equals(request.pin()) || !e.event().equals(request.event())
                || !Objects.equals(e.active(),request.active()) || key.serial().equals(e.active())) throw new Conflict();
        files(key,e.pin());
        try {
            return db.queryForObject("select promarker_publish(?,?,?,?,?,?,?,?)",Long.class,
                owner.subject(),owner.tenant(),key.scope(),key.id(),key.serial(),e.pin(),e.active(),Long.valueOf(e.event()));
        } catch (org.springframework.dao.DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql && "P0001".equals(sql.getSQLState()))
                throw new Conflict();
            throw ex;
        }
    }

    public void check(Decision d) {
        if (d == null || d.evidence() == null || d.evidence().isBlank() || d.evidence().length() > 512 ||
            d.evidence().chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
        var e = entry(d.target());
        if (!e.pin().equals(d.pin()) || !e.event().equals(d.event()) || !Objects.equals(e.active(), d.active()))
            throw new Conflict();
        if (!("approve".equals(d.action()) && e.canApprove() || "publish".equals(d.action()) && e.canPublish()))
            throw new AccessDeniedException("decision denied");
    }

    public long decide(Decision d) throws Exception {
        check(d);
        var key = d.target();
        files(key, d.pin());
        try {
            return db.queryForObject("select promarker_web_decide(?,?,?,?,?,?,?,?,?,?)", Long.class,
                owner.subject(), owner.tenant(), key.scope(), key.id(), key.serial(), d.pin(), d.action(),
                d.active(), d.evidence(), Long.valueOf(d.event()));
        } catch (org.springframework.dao.DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql && "P0001".equals(sql.getSQLState()))
                throw new Conflict();
            throw ex;
        }
    }
}
