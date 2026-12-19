package jp.vemi.mirel.apps.mste.mcp;

import java.security.MessageDigest;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.*;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.engine.StencilSource;
import jp.vemi.ste.domain.engine.StencilInputs;
import static jp.vemi.mirel.foundation.mcp.McpResourceMetadata.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcOperations;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/** The legacy stencil master has no tenant column. Only read explicitly published revisions. */
public final class PublishedStencils {
    private final JdbcOperations db;
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
    private static final String OWNER = " from mcp_publication where tenant_id=? and subject_id=? and client_id=?";
    private record Revision(String id, String serial, String name, String hash) {
        Map<String,String> summary() { return Map.of("id", id, "serial", serial, "name", name); }
    }

    private final boolean generation;
    private final StructuredInputs structured;
    private record Loaded(StencilSettingsYml settings, StructuredContract contract) {}

    public PublishedStencils(JdbcOperations db) { this(db, false); }
    public PublishedStencils(JdbcOperations db, boolean generation) {
        this.structured = new StructuredInputs(db);
        this.db = db;
        this.generation = generation;
        if (generation) db.execute("select revision_sha256 from mcp_publication where false");
    }

    public boolean permitted(Actor actor, Tool tool) {
        if (GENERATE.equals(tool.scope()) && generation)
            return Boolean.TRUE.equals(db.queryForObject("select exists(select 1" + OWNER +
                " and revision_sha256 is not null)", Boolean.class, actor.tenant(), actor.subject(), actor.client()));
        return READ.equals(tool.scope()) && Boolean.TRUE.equals(db.queryForObject(
            "select exists(select 1" + OWNER + ")", Boolean.class, actor.tenant(), actor.subject(), actor.client()));
    }

    public List<Tool> catalog() {
        var tools = new ArrayList<>(List.of(new Tool("promarker_search", "promarker:read",
            "Find up to 50 published revisions by ID, name or serial", Map.of("query", false), this::search),
            new Tool("promarker_describe", "promarker:read", "Read published input fields",
                Map.of("id", true, "serial", true), this::describe),
            operation("validate", READ, "Validate inputs without rendering")));
        if (generation) {
            tools.add(operation("preview", GENERATE, "Preview output paths and digests"));
            tools.add(operation("generate", GENERATE, "Validate and return a ZIP without installing any files"));
        }
        return List.copyOf(tools);
    }

    private Tool operation(String operation, String scope, String description) {
        var fields = new LinkedHashMap<>(Map.of("id", true, "serial", true, "inputs", false));
        fields.put("pin", false);
        fields.put("bindings", false);
        if ("generate".equals(operation)) fields.put("previewToken", false);
        return new Tool("promarker_" + operation, scope, description, fields,
            (actor, args) -> process(actor, args, operation));
    }

    public Map<String,Object> upload(Actor actor, Map<String,Object> args, String sha, byte[] bytes) {
        if (!actor.scopes().contains(READ)) throw Rejected.unavailable();
        var loaded = load(revision(actor, args)).orElseThrow(Rejected::unavailable);
        if (loaded.contract() == null) throw Rejected.unsupportedInputs();
        try {
            return structured.upload(actor, args, loaded.contract(), sha, bytes);
        } catch (Rejected rejected) {
            throw rejected;
        } catch (Exception failure) {
            throw Rejected.unavailable();
        }
    }

    private static final String SELECT = "select stencil_id, serial, stencil_name, settings_sha256" + OWNER;
    private static final org.springframework.jdbc.core.RowMapper<Revision> ROW = (rs, i) ->
        new Revision(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));

    private Map<String,Object> search(Actor actor, Map<String,Object> args) {
        var rows = db.query(SELECT + """
             and strpos(lower(stencil_id || ' ' || stencil_name || ' ' || serial),lower(?)) > 0
             order by stencil_id, serial desc limit 50
            """, ROW, actor.tenant(), actor.subject(), actor.client(), args.getOrDefault("query", ""));
        return Map.of("stencils", rows.stream().filter(row -> load(row).isPresent()).map(Revision::summary).toList());
    }

    private Revision revision(Actor actor, Map<String,Object> args) {
        return db.query(SELECT + " and stencil_id=? and serial=?", ROW,
            actor.tenant(), actor.subject(), actor.client(), args.get("id"), args.get("serial"))
            .stream().findFirst().orElseThrow(Rejected::unavailable);
    }

    private String approved(Actor actor, Revision revision) {
        if (!generation || !actor.scopes().contains(GENERATE)) return null;
        return db.queryForObject("select revision_sha256" + OWNER +
            " and stencil_id=? and serial=? and settings_sha256=?", String.class, actor.tenant(), actor.subject(),
            actor.client(), revision.id(), revision.serial(), revision.hash());
    }

    private Map<String,Object> process(Actor actor, Map<String,Object> args, String operation) {
        var revision = revision(actor, args);
        var loaded = load(revision).orElseThrow(Rejected::unavailable);
        boolean generate = !"validate".equals(operation);
        boolean preview = "preview".equals(operation);
        String hash = generate ? approved(actor, revision) : null;
        if (generate && hash == null) throw Rejected.unavailable();
        var contract = loaded.contract();
        try {
            Map<String,Object> values;
            if (contract != null) {
                values = structured.resolve(actor, args, contract);
                if (generate && !contract.pin.equals(hash)) throw Rejected.unavailable();
                if (generate && !preview) structured.checkPreview(actor, args, contract, values);
            } else {
                if (args.containsKey("bindings") || args.containsKey("pin") || args.containsKey("previewToken"))
                    throw Rejected.unsupportedInputs();
                values = legacy(loaded.settings(), args, generate);
            }
            if (!generate) return Map.of("id", revision.id(), "serial", revision.serial(), "valid", true);
            var source = StencilSource.resolve(revision.id(), revision.serial(), resolver);
            var output = StencilArchive.render(source, hash, revision.hash(), values, !preview);
            if (contract != null && !hash.equals(approved(actor, revision))) throw Rejected.unavailable();
            var result = contract == null ? new HashMap<>(output) :
                structured.finish(actor, args, contract, values, output, preview);
            result.put("id", revision.id());
            result.put("serial", revision.serial());
            return result;
        } catch (Rejected rejected) {
            throw rejected;
        } catch (Exception invalid) {
            throw Rejected.unavailable();
        }
    }

    private Map<String,Object> legacy(StencilSettingsYml settings, Map<String,Object> args, boolean generate) {
        var values = new TreeMap<String,Object>();
        var supplied = (Map<?,?>) args.getOrDefault("inputs", Map.of());
        var allowed = new HashSet<String>();
        var derived = new HashSet<String>();
        for (var field : settings.getInputs()) {
            String id = (String) field.get("id");
            if (!supported(field)) throw Rejected.unsupportedInputs(id);
            if (field.containsKey("reference")) derived.add(id);
            else allowed.add(id);
        }
        var errors = new ArrayList<Map<String,String>>();
        for (var key : supplied.keySet()) {
            if (derived.contains(key)) errors.add(Map.of("field", (String) key, "code", "READ_ONLY"));
            else if (!allowed.contains(key)) errors.add(Map.of("code","UNKNOWN_FIELD"));
        }
        if (!errors.isEmpty()) throw Rejected.invalidInputs(errors);
        supplied.forEach((k,v) -> {
            if (!(v instanceof String s && s.length() <= 4096 || v instanceof Boolean
                    || v instanceof Number n && Double.isFinite(n.doubleValue()))) throw Rejected.invalidInputs();
            values.put((String) k, v);
        });
        for (var issue : StencilInputs.violations(settings, values))
            errors.add(Map.of("field", issue.field(), "code", issue.code()));
        if (!errors.isEmpty()) throw Rejected.invalidInputs(errors);
        if (!generate) return values;
        for (var field : settings.getInputs()) {
            if (field.get("reference") instanceof String ref && values.containsKey(ref))
                values.put((String)field.get("id"), values.get(ref));
        }
        return values;
    }

    private static boolean supported(Map<String,Object> field) {
        var type = field.get("type");
        return type != null && !"file".equals(type) && !"password".equals(type);
    }

    private Map<String,Object> describe(Actor actor, Map<String,Object> args) {
        var revision = revision(actor, args);
        var loaded = load(revision).orElseThrow(Rejected::unavailable);
        var contract = loaded.contract();
        if (contract != null) {
            var mappings = new TreeMap<String,Object>();
            contract.mappings.fields().forEachRemaining(entry -> {
                var m = entry.getValue();
                mappings.put(entry.getKey(), Map.of("selector", m.path("selector"),
                    "upload", m.path("upload").asBoolean(), "managed", m.path("managed").asBoolean(),
                    "outputs", m.path("outputs").findValuesAsText("path")));
            });
            return Map.of("id", revision.id(), "serial", revision.serial(), "pin", contract.pin,
                "generationAllowed", contract.pin.equals(approved(actor, revision)), "schemaVersion", 1,
                "inputSchema", contract.schema, "rules", contract.rules, "mappings", mappings);
        }
        var settings = loaded.settings();
        var fields = settings.getInputs();
        return Map.of("id", revision.id(), "serial", revision.serial(),
            "generationAllowed", fields.stream().allMatch(PublishedStencils::supported) && approved(actor, revision) != null,
            "inputs", fields.stream().map(PublishedStencils::inputView).toList());
    }

    private static Map<String,Object> inputView(Map<String,Object> field) {
        var view = new LinkedHashMap<String,Object>();
        for (String key : List.of("id", "name", "type"))
            if (field.get(key) instanceof String value) view.put(key, value);
        boolean derived = field.containsKey("reference");
        view.put("readOnly", derived);
        view.put("supported", supported(field));
        if (derived || !supported(field)) return view;
        view.put("hasDefault", field.get("value") != null);
        var rules = StencilInputs.rules(field);
        var validation = new LinkedHashMap<String,Object>();
        validation.put("required", StencilInputs.required(field));
        boolean numeric = "number".equals(field.get("type"));
        if (rules.get("minLength") instanceof Number min) validation.put(numeric ? "minimum" : "minLength", min);
        if (rules.get("maxLength") instanceof Number max && (numeric || max.intValue() > 0))
            validation.put(numeric ? "maximum" : "maxLength", max);
        // Previously approved settings may contain private literals. Require an explicit opt-in.
        if (Boolean.TRUE.equals(field.get("mcpPublicConstraints"))) {
            if (rules.get("pattern") instanceof String re) validation.put("pattern", re);
            if (field.get("options") instanceof List<?> options && !options.isEmpty()) {
                var values = options.stream().map(o -> o instanceof Map<?,?> m ? m.get("value") : o).toList();
                if (values.stream().allMatch(v -> v instanceof String || v instanceof Number || v instanceof Boolean))
                    view.put("options", values.stream().map(String::valueOf).toList());
            }
        }
        view.put("validation", validation);
        return view;
    }

    private Optional<Loaded> load(Revision revision) {
        try {
            if (!revision.id().equals(StencilSource.canonical(revision.id()))) return Optional.empty();
            var source = StencilSource.resolve(revision.id(), revision.serial(), resolver);
            try (var stream = source.settings().getInputStream()) {
                byte[] bytes = stream.readNBytes(65537);
                if (bytes.length > 65536 || !revision.hash().equals(HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bytes)))) return Optional.empty();
                var options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                options.setMaxAliasesForCollections(0);
                var settings = new Yaml(options).loadAs(new java.io.ByteArrayInputStream(bytes), StencilSettingsYml.class);
                var config = settings.getStencil().getConfig();
                if (revision.id().equals(config.getId()) && revision.serial().equals(config.getSerial())
                        && revision.name().equals(config.getName())) {
                    var definition = settings.getStencil().getInputContract();
                    if (definition == null) return Optional.of(new Loaded(settings, null));
                    if (!settings.getInputs().isEmpty()) return Optional.empty();
                    return Optional.of(new Loaded(settings, StructuredContract.load(source, revision.hash(), definition)));
                }
            }
        } catch (Exception unavailable) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
