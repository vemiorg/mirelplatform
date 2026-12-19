package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.cache.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import jp.vemi.mirel.foundation.mcp.McpGateway.*;
import org.springframework.jdbc.core.JdbcOperations;
import static jp.vemi.mirel.apps.mste.mcp.StructuredContract.*;

/** Short-lived, node-local receipts. Neither raw workbook bytes nor input values are logged. */
final class StructuredInputs {
    private record Scope(String tenant, String subject, String client, String id, String serial, String pin, String settingsHash) {}
    private record BookKey(Scope owner, String mapping, String handle, String revision, String digest) {}
    private record Preview(Scope owner, String inputHash, String filesHash) {}
    private final JdbcOperations db;
    private final Cache<BookKey, WorkbookInput> books = CacheBuilder.newBuilder()
        .expireAfterWrite(10, TimeUnit.MINUTES).maximumWeight(1000000)
        .weigher((BookKey key, WorkbookInput book) -> Math.max(book.cells(), 10000)).build();
    private final Cache<String, Preview> tickets = CacheBuilder.newBuilder()
        .expireAfterWrite(5, TimeUnit.MINUTES).maximumSize(4096).build();

    StructuredInputs(JdbcOperations db) { this.db = db; }

    private static Scope scope(Actor actor, Map<String,Object> args, StructuredContract contract) {
        if (!contract.pin.equals(args.get("pin"))) throw problem("stale_revision");
        return new Scope(actor.tenant(), actor.subject(), actor.client(),
            (String)args.get("id"), (String)args.get("serial"), contract.pin, contract.settingsHash);
    }

    private static String text(Map<?,?> map, String key) {
        if (map.get(key) instanceof String s && !s.isBlank() && s.length() <= 128) return s;
        throw problem("source");
    }

    private static JsonNode mapping(StructuredContract contract, String name, String kind) {
        JsonNode mapping = contract.mappings.path(name);
        if (!mapping.path(kind).asBoolean(false)) throw problem("mapping");
        return mapping;
    }

    Map<String,Object> upload(Actor actor, Map<String,Object> args, StructuredContract contract,
                              String sha, byte[] bytes) throws Exception {
        var owner = scope(actor, args, contract);
        String name = text(args,"mapping");
        var spec = mapping(contract, name, "upload");
        if (!StencilArchive.hash(bytes).equals(sha)) throw problem("digest");
        var book = WorkbookInput.read(bytes, spec);
        String handle = UUID.randomUUID().toString();
        books.put(new BookKey(owner, name, handle, null, sha), book);
        return Map.of("uploadId", handle, "sha256", sha, "expiresIn", 600);
    }

    private record Grant(String where, Object[] params, BookKey key) {}

    private Grant grant(Scope owner, Map<?,?> binding) throws Exception {
        var selector = binding.get("selector");
        String source = text(binding, "source"), revision = text(binding,"revision"), name = text(binding,"mapping");
        // The publisher grants an exact row selector and a mapping (column projection). Recheck every use.
        var params = new Object[]{owner.tenant(), owner.subject(), owner.client(), owner.id(), owner.serial(),
            owner.settingsHash(), name, source, revision, JSON.writeValueAsString(selector)};
        String where = """
             from mcp_workbook where tenant_id=? and subject_id=? and client_id=? and stencil_id=?
             and serial=? and settings_sha256=? and mapping_id=? and source_id=? and revision=?
             and selector_json=? and expires_at>current_timestamp
            """;
        String sha = db.queryForObject("select content_sha256" + where, String.class, params);
        if (sha == null || !sha.equals(binding.get("sha256"))) throw Rejected.unavailable();
        var key = new BookKey(owner, name, source, revision, sha);
        return new Grant(where, params, key);
    }

    private WorkbookInput managed(Scope owner, Map<?,?> binding, JsonNode spec) throws Exception {
        Grant grant = grant(owner, binding);
        var key = grant.key();
        var cached = books.getIfPresent(key);
        if (cached != null) return cached;
        byte[] bytes = db.queryForObject("select content" + grant.where(), byte[].class, grant.params());
        if (bytes == null || !key.digest().equals(StencilArchive.hash(bytes))) throw Rejected.unavailable();
        var book = WorkbookInput.read(bytes, spec);
        books.put(key, book);
        return book;
    }

    Map<String,Object> resolve(Actor actor, Map<String,Object> args, StructuredContract contract) throws Exception {
        var owner = scope(actor, args, contract);
        if (!(args.get("inputs") instanceof Map<?,?> supplied)) throw problem("required");
        var values = new TreeMap<String,Object>();
        supplied.forEach((k,v) -> values.put((String)k,v));
        var cells = new HashMap<String,String>();
        if (args.containsKey("bindings")) {
            var binding = (Map<?,?>)((List<?>)args.get("bindings")).getFirst();
            boolean upload = binding.containsKey("uploadId");
            if (!binding.keySet().equals(upload ? Set.of("mapping","selector","uploadId","sha256")
                    : Set.of("mapping","selector","source","revision","sha256"))) throw problem("source");
            String name = text(binding, "mapping");
            var spec = mapping(contract, name, upload ? "upload" : "managed");
            if (!(binding.get("selector") instanceof Map<?,?> selector)
                    || !spec.path("selector").isArray() || spec.get("selector").size() != selector.size())
                throw problem("selector");
            for (JsonNode field : spec.get("selector")) text(selector, field.asText());
            var book = upload ? books.getIfPresent(new BookKey(owner, name, text(binding,"uploadId"), null, text(binding,"sha256")))
                : managed(owner, binding, spec);
            if (book == null) throw Rejected.unavailable();
            book.bind(selector, values, cells);
            if (!upload) cells.clear(); // Physical locations could reveal the size of a private ledger.
        }
        contract.validate(values, cells);
        return values;
    }

    private static String inputHash(Map<String,Object> args, Map<String,Object> values) throws Exception {
        return StencilArchive.hash(JSON.writeValueAsBytes(List.of(values, args.getOrDefault("bindings", List.of()))));
    }

    void checkPreview(Actor actor, Map<String,Object> args, StructuredContract contract,
                      Map<String,Object> values) throws Exception {
        if (!(args.get("previewToken") instanceof String token)) throw problem("stale_preview");
        Preview p = tickets.getIfPresent(token);
        if (p == null || !p.owner().equals(scope(actor,args,contract)) || !p.inputHash().equals(inputHash(args,values)))
            throw problem("stale_preview");
    }

    Map<String,Object> finish(Actor actor, Map<String,Object> args, StructuredContract contract,
                              Map<String,Object> values, Map<String,Object> output, boolean preview)
            throws Exception {
        var owner = scope(actor, args, contract);
        if (args.get("bindings") instanceof List<?> bindings && bindings.getFirst() instanceof Map<?,?> binding
                && binding.containsKey("source")) grant(owner, binding);
        var stamp = new Preview(owner, inputHash(args, values),
            StencilArchive.hash(JSON.writeValueAsBytes(output.get("files"))));
        var response = new HashMap<String,Object>();
        response.put("pin", owner.pin());
        if (preview) {
            String token = UUID.randomUUID().toString();
            tickets.put(token, stamp);
            response.put("previewToken", token);
            response.put("expiresIn", 300);
            response.put("files", output.get("files"));
            response.put("stencilSha256", output.get("stencilSha256"));
        } else {
            if (!(args.get("previewToken") instanceof String token) || !tickets.asMap().remove(token, stamp))
                throw problem("stale_preview");
            response.putAll(output);
        }
        return response;
    }
}
