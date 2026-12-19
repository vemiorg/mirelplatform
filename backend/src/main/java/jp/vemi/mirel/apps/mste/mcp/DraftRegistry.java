package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;
import jp.vemi.mirel.foundation.mcp.McpIdentity.Owner;
import org.springframework.jdbc.core.JdbcOperations;

/** Persist only source bytes from an isolated, successful re-run. Never resolve or execute a draft here. */
public final class DraftRegistry {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final JdbcOperations db;
    private final Predicate<Owner> authorized;

    public DraftRegistry(JdbcOperations db, Predicate<Owner> authorized) {
        this.db = db;
        this.authorized = authorized;
        db.execute("select source_files from promarker_draft where false");
    }

    public record Submission(Owner owner, String source, String serial, String request, String output) {
        public Submission {
            if (!source.matches("[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+@([0-9a-f]{40}|[0-9a-f]{64})")
                || source.length() > 256 || !serial.matches("[0-9]{6}[A-Z]")
                || !request.matches("[0-9a-f]{64}") || !output.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException();
        }
    }

    public boolean allowed(Submission item) { return authorized.test(item.owner()); }

    public static final class Conflict extends RuntimeException {}

    public JsonNode submit(Submission item, byte[] raw, JsonNode result) throws Exception {
        var owner = item.owner();
        if (!allowed(item)) throw new org.springframework.security.access.AccessDeniedException("not allowed");
        String id = result.path("id").asText("");
        if (!id.matches("(/[a-zA-Z0-9_-]+)+") || id.length() > 256 ||
            !"draft".equals(result.path("mode").asText()) || result.has("error") ||
            !item.serial().equals(result.path("serial").asText()) ||
            !item.request().equals(StencilArchive.hash(raw)) || !item.request().equals(result.path("requestSha256").asText()))
            throw new Conflict();

        var outputs = new TreeMap<String,byte[]>();
        result.path("outputs").fields().forEachRemaining(entry ->
            outputs.put(entry.getKey(), entry.getValue().textValue().getBytes(StandardCharsets.UTF_8)));
        if (outputs.isEmpty() || !item.output().equals(StencilArchive.fingerprint(outputs))) throw new Conflict();

        var files = new TreeMap<String,byte[]>();
        var packet = JSON.readTree(raw);
        var source = packet.required("files");
        for (var fields = source.fields(); fields.hasNext();) {
            var file = fields.next();
            files.put(file.getKey(), file.getValue().binaryValue());
        }
        String pin = StencilArchive.fingerprint(files);
        if (!pin.equals(result.path("stencilSha256").asText()) || !pin.equals(packet.path("stencilSha256").asText()))
            throw new Conflict();
        String settings = StencilArchive.hash(files.get("stencil-settings.yml"));
        int inserted = db.update("""
            insert into promarker_draft(tenant_id,stencil_id,serial,revision_sha256,settings_sha256,
                request_sha256,output_sha256,source_ref,submitted_by,source_files)
            values (?,?,?,?,?,?,?,?,?,?) on conflict (tenant_id,stencil_id,serial) do nothing
            """, owner.tenant(), id, item.serial(), pin, settings, item.request(), item.output(),
            item.source(), owner.subject(), JSON.writeValueAsBytes(files));
        if (inserted == 0 && !Boolean.TRUE.equals(db.queryForObject("""
            select exists(select 1 from promarker_draft where tenant_id=? and stencil_id=? and serial=?
                and revision_sha256=? and request_sha256=? and output_sha256=? and source_ref=? and submitted_by=?)
            """, Boolean.class, owner.tenant(), id, item.serial(), pin, item.request(), item.output(),
                item.source(), owner.subject()))) throw new Conflict();
        return JSON.valueToTree(Map.of("mode","submitted", "id",id, "serial",item.serial(), "stencilSha256",pin,
            "requestSha256",item.request(), "outputSha256",item.output(), "source",item.source(),
            "tenant",owner.tenant(), "replayed",inserted == 0));
    }
}
