package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import jp.vemi.mirel.apps.mste.mcp.DraftReviews.Conflict;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import jp.vemi.ste.domain.engine.StencilSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Private, mutable source only. Never pass an unverified Web file to the rendering engine. */
public record WorkingCopies(JdbcTemplate db, TransactionTemplate tx, DraftRegistry registry, Trial trial) {
    private static final ObjectMapper JSON = new ObjectMapper();
    static final int SOURCE_LIMIT = 1048576;
    public interface Trial { JsonNode run(byte[] packet) throws Exception; }
    public record Key(String id, String serial, UUID version) {}
    public record Work(Key key, Map<String,String> files, boolean createOnly) {
        public Work(Key key, Map<String,String> files) { this(key,files,false); }
        @Override public String toString() { return "Work[" + key + "]"; }
    }
    public record Test(Key key, Map<String,Object> inputs, String output) {
        @Override public String toString() { return "Test[" + key + "]"; }
    }
    public static final class OutputChanged extends RuntimeException {}
    public static final class IdInUse extends RuntimeException {}
    public static final class SerialInUse extends RuntimeException {}
    public static final class HeaderMismatch extends RuntimeException {}
    public static final class InvalidTrial extends RuntimeException {}

    public List<Key> list(Owner owner) {
        return db.query("""
            select stencil_id, serial, version from promarker_work
            where tenant_id=? and subject_id=? order by saved_at desc
            """, (rs,n) -> new Key(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class)),
            owner.tenant(),owner.subject());
    }

    public Work read(Owner owner, Key key) throws Exception {
        if (key == null || key.version() == null) throw new IllegalArgumentException();
        var rows = db.queryForList("""
            select files from promarker_work where tenant_id=? and subject_id=? and stencil_id=? and serial=? and version=?
            """,byte[].class,owner.tenant(),owner.subject(),key.id(),key.serial(),key.version());
        if (rows.isEmpty()) throw new Conflict();
        return new Work(key,JSON.readValue(rows.getFirst(),new TypeReference<>() {}));
    }

    private static SortedMap<String,byte[]> bytes(Map<String,String> files) {
        if (files == null || !files.containsKey("stencil-settings.yml") || files.size() > 128)
            throw new IllegalArgumentException();
        var paths = new HashSet<String>();
        var result = new TreeMap<String,byte[]>();
        int remaining = SOURCE_LIMIT;
        for (var file : files.entrySet()) {
            try { StencilArchive.checkPath(file.getKey(),paths); }
            catch (RuntimeException invalid) { throw new IllegalArgumentException(); }
            if (file.getValue() == null || file.getValue().indexOf(0) >= 0) throw new IllegalArgumentException();
            byte[] raw = file.getValue().getBytes(StandardCharsets.UTF_8);
            remaining -= raw.length;
            if (remaining < 0) throw new IllegalArgumentException();
            result.put(file.getKey(),raw);
        }
        return result;
    }

    public Key save(Owner owner, Work work) throws Exception {
        var k = work.key();
        if (k == null || k.id() == null || k.id().length()>256 || !k.id().matches("(/[a-zA-Z0-9_-]+)+")
                || k.serial() == null || !k.serial().matches("[0-9]{6}[A-Z]")) throw new IllegalArgumentException();
        if (work.createOnly()) {
            if (k.version() != null) throw new IllegalArgumentException();
            if (Boolean.TRUE.equals(db.queryForObject("""
                select exists(select 1 from promarker_draft where tenant_id=? and stencil_id=?)
                """, Boolean.class, owner.tenant(), k.id()))
                || !StencilSource.versions(k.id(), new PathMatchingResourcePatternResolver()).isEmpty())
                throw new IdInUse();
        }
        bytes(work.files());
        StencilHeader.read(work.files().get("stencil-settings.yml")).ifPresent(header -> {
            if (!k.id().equals(header.id()) || !k.serial().equals(header.serial())) throw new HeaderMismatch();
        });
        var version = UUID.randomUUID();
        var files = JSON.writeValueAsBytes(work.files());
        if (files.length > 2097152) throw new IllegalArgumentException();
        int changed = k.version() == null ? db.update("""
            insert into promarker_work(tenant_id,subject_id,stencil_id,serial,version,files) values (?,?,?,?,?,?)
            on conflict do nothing
            """,owner.tenant(),owner.subject(),k.id(),k.serial(),version,files) : db.update("""
            update promarker_work set serial=?,version=?,files=?,saved_at=clock_timestamp()
            where tenant_id=? and subject_id=? and stencil_id=? and version=?
            """,k.serial(),version,files,owner.tenant(),owner.subject(),k.id(),k.version());
        if (changed != 1) throw new Conflict();
        return new Key(k.id(),k.serial(),version);
    }

    /** Run outside the DB transaction. On confirmation consume the exact version and insert atomically. */
    public Object test(Owner owner, Test request, boolean confirm) throws Exception {
        var key = request.key();
        var source = bytes(read(owner,key).files());
        if (request.inputs() == null) throw new IllegalArgumentException();
        var pin = StencilArchive.fingerprint(source);
        byte[] packet = JSON.writeValueAsBytes(Map.of("files",source,"inputs",request.inputs(),"stencilSha256",pin));
        var reply = trial.run(packet);
        if (reply.has("error") || !key.id().equals(reply.path("id").asText())
                || !key.serial().equals(reply.path("serial").asText()) || !pin.equals(reply.path("stencilSha256").asText())
                || !reply.path("outputs").isObject() || reply.path("outputs").isEmpty()) throw new InvalidTrial();
        var outputs = new TreeMap<String,byte[]>();
        reply.path("outputs").fields().forEachRemaining(f ->
            outputs.put(f.getKey(),f.getValue().asText().getBytes(StandardCharsets.UTF_8)));
        String output = StencilArchive.fingerprint(outputs);
        if (!confirm) return Map.of("outputs",reply.get("outputs"),"output",output);
        if (!output.equals(request.output())) throw new OutputChanged();
        var submission = new DraftRegistry.Submission(owner,"web/editor@" + pin,key.serial(),StencilArchive.hash(packet),output);
        return tx.execute(status -> {
            if (db.update("""
                delete from promarker_work where tenant_id=? and subject_id=? and stencil_id=? and version=?
                """,owner.tenant(),owner.subject(),key.id(),key.version()) != 1) throw new Conflict();
            try { return registry.submit(submission,packet,reply); }
            catch (DraftRegistry.Conflict conflict) { throw new SerialInUse(); }
            catch (RuntimeException failure) { throw failure; }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        });
    }
}
