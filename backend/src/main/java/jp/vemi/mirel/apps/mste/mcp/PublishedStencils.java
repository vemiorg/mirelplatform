package jp.vemi.mirel.apps.mste.mcp;

import java.security.MessageDigest;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.*;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.engine.StencilSource;
import jp.vemi.ste.domain.engine.StencilInputs;
import static jp.vemi.mirel.apps.mste.mcp.ScalarInputs.supported;
import static jp.vemi.mirel.foundation.mcp.McpResourceMetadata.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcOperations;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/** The legacy stencil master has no tenant column. Only read explicitly published revisions. */
public final class PublishedStencils {
    private final JdbcOperations db;
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
    private final String ownerSql;
    private final String visibility;
    private final String selectSql;
    private record Revision(String id, String serial, String name, String hash, String sourcePin) {
        Map<String,String> summary() { return Map.of("id", id, "serial", serial, "name", name); }
    }

    private static final String STATUS = "promarker_revision_status";
    private static final String STATUS_FROM =
        " from promarker_revision_state where tenant_id=? and subject_id=? and client_id=?";
    private final boolean managedCatalog;
    private final boolean generation;
    private final StructuredInputs structured;
    private record Loaded(StencilSettingsYml settings, StructuredContract contract, SortedMap<String,byte[]> files) {}

    public PublishedStencils(JdbcOperations db) { this(db, false); }
    public PublishedStencils(JdbcOperations db, boolean generation) { this(db, generation, false); }
    public PublishedStencils(JdbcOperations db, boolean generation, boolean catalog) {
        this(db,generation,catalog,false);
    }

    public static PublishedStencils web(JdbcOperations db, boolean generation) {
        return new PublishedStencils(db,generation,true,true);
    }

    private PublishedStencils(JdbcOperations db, boolean generation, boolean catalog, boolean web) {
        visibility = web ? "promarker_web_visible" : catalog ? "promarker_visible" : "mcp_publication";
        ownerSql = " from " + visibility
            + " where tenant_id=? and subject_id=? and client_id=?";
        selectSql = "select stencil_id, serial, stencil_name, settings_sha256, "
            + (catalog ? "source_pin" : "null") + ownerSql;
        managedCatalog = catalog && !web;
        if (catalog) {
            db.execute("select source_pin from " + visibility + " where false");
            if (!web) db.execute("select active_serial from promarker_revision_state where false");
        }
        this.structured = new StructuredInputs(db);
        this.db = db;
        this.generation = generation;
        if (generation) db.execute("select revision_sha256 from mcp_publication where false");
    }

    /** Only expose searchable labels from the exact visible revision, including existing publications. */
    public List<Map<String,Object>> webIndex(Actor actor) {
        if (!"promarker_web_visible".equals(visibility) || !"web".equals(actor.client()))
            throw Rejected.unavailable();
        return db.query("""
            select v.stencil_id, v.serial, v.settings_sha256,
                decode(convert_from(d.source_files,'UTF8')::json ->> 'stencil-settings.yml','base64') as settings
            from promarker_web_visible v join promarker_draft d using (tenant_id,stencil_id,serial)
            where v.tenant_id=? and v.subject_id=? and v.client_id='web' and d.revision_sha256=v.source_pin
            order by v.stencil_id, v.serial desc
            """,(rs,n) -> {
                var id = rs.getString(1);
                var serial = rs.getString(2);
                var row = new LinkedHashMap<String,Object>();
                row.put("id",id);
                row.put("serial",serial);
                byte[] settings = rs.getBytes(4);
                if (settings != null && settings.length <= 65536 && StencilArchive.hash(settings).equals(rs.getString(3))) {
                    StencilHeader.read(new String(settings, java.nio.charset.StandardCharsets.UTF_8))
                        .filter(h -> id.equals(h.id()) && serial.equals(h.serial())).ifPresent(h -> {
                            if (!h.name().isBlank() && h.name().length() <= 200) row.put("name",h.name());
                            if (!h.useCase().isBlank() && h.useCase().length() <= 256) row.put("useCase",h.useCase());
                            if (!h.tags().isEmpty()) row.put("tags",h.tags());
                        });
                }
                return row;
            },actor.tenant(),actor.subject());
    }

    public boolean permitted(Actor actor, Tool tool) {
        if (STATUS.equals(tool.name()) && managedCatalog)
            return Boolean.TRUE.equals(db.queryForObject("select exists(select 1" + STATUS_FROM + ")",
                Boolean.class, actor.tenant(), actor.subject(), actor.client()));
        if (GENERATE.equals(tool.scope()) && generation)
            return Boolean.TRUE.equals(db.queryForObject("select exists(select 1" + ownerSql +
                " and revision_sha256 is not null)", Boolean.class, actor.tenant(), actor.subject(), actor.client()));
        return READ.equals(tool.scope()) && Boolean.TRUE.equals(db.queryForObject(
            "select exists(select 1" + ownerSql + ")", Boolean.class, actor.tenant(), actor.subject(), actor.client()));
    }

    public List<Tool> catalog() {
        var tools = new ArrayList<>(List.of(new Tool("promarker_search", "promarker:read",
            "Find up to 50 published revisions by ID, name or serial", Map.of("query", false), this::search),
            new Tool("promarker_describe", "promarker:read", "Read published input fields",
                Map.of("id", true, "serial", true), this::describe),
            operation("validate", READ, "Validate inputs without rendering")));
        if (managedCatalog) {
            tools.add(new Tool(STATUS, READ, "Check the deployment state of an exact previously published revision",
                Map.of("id",true,"serial",true,"pin",true), this::revisionStatus));
        }
        if (generation) {
            tools.add(operation("preview", GENERATE, "Preview output paths and digests"));
            tools.add(operation("generate", GENERATE, "Validate and return a ZIP without installing any files"));
        }
        return List.copyOf(tools);
    }

    private Map<String,Object> revisionStatus(Actor actor, Map<String,Object> args) {
        var rows = db.queryForList("select active_serial" + STATUS_FROM +
            " and stencil_id=? and serial=? and revision_sha256=?", String.class,
            actor.tenant(), actor.subject(), actor.client(), args.get("id"), args.get("serial"), args.get("pin"));
        if (rows.isEmpty()) throw Rejected.unavailable();
        var active = rows.stream().filter(Objects::nonNull).distinct().sorted().toList();
        String state = active.isEmpty() ? "retired" : active.contains(args.get("serial")) ? "current" : "superseded";
        return Map.of("id", args.get("id"), "serial", args.get("serial"), "pin", args.get("pin"),
            "state", state, "activeSerials", active);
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
        var loaded = load(actor, revision(actor, args)).orElseThrow(Rejected::unavailable);
        if (loaded.contract() == null) throw Rejected.unsupportedInputs();
        try {
            return structured.upload(actor, args, loaded.contract(), sha, bytes);
        } catch (Rejected rejected) {
            throw rejected;
        } catch (Exception failure) {
            throw Rejected.unavailable();
        }
    }

    private static final org.springframework.jdbc.core.RowMapper<Revision> ROW = (rs, i) ->
        new Revision(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5));

    private Map<String,Object> search(Actor actor, Map<String,Object> args) {
        var rows = db.query(selectSql + """
             and strpos(lower(stencil_id || ' ' || stencil_name || ' ' || serial),lower(?)) > 0
             order by stencil_id, serial desc limit 50
            """, ROW, actor.tenant(), actor.subject(), actor.client(), args.getOrDefault("query", ""));
        return Map.of("stencils", rows.stream().filter(row -> load(actor, row).isPresent()).map(Revision::summary).toList());
    }

    private Revision revision(Actor actor, Map<String,Object> args) {
        return db.query(selectSql + " and stencil_id=? and serial=?", ROW,
            actor.tenant(), actor.subject(), actor.client(), args.get("id"), args.get("serial"))
            .stream().findFirst().orElseThrow(Rejected::unavailable);
    }

    private String approved(Actor actor, Revision revision) {
        if (!generation || !actor.scopes().contains(GENERATE)) return null;
        return db.queryForObject("select revision_sha256" + ownerSql +
            " and stencil_id=? and serial=? and settings_sha256=?", String.class, actor.tenant(), actor.subject(),
            actor.client(), revision.id(), revision.serial(), revision.hash());
    }

    private Map<String,Object> process(Actor actor, Map<String,Object> args, String operation) {
        var revision = revision(actor, args);
        var loaded = load(actor, revision).orElseThrow(Rejected::unavailable);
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
                values = ScalarInputs.resolve(loaded.settings(), (Map<?,?>)args.getOrDefault("inputs", Map.of()), generate);
            }
            if (!generate) return Map.of("id", revision.id(), "serial", revision.serial(), "valid", true);
            var output = loaded.files() == null
                ? StencilArchive.render(StencilSource.resolve(revision.id(), revision.serial(), resolver),
                    hash, revision.hash(), values, !preview)
                : StencilArchive.render(loaded.files(), hash, values, !preview);
            if (!hash.equals(approved(actor, revision))) throw Rejected.unavailable();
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

    private Map<String,Object> describe(Actor actor, Map<String,Object> args) {
        var revision = revision(actor, args);
        var loaded = load(actor, revision).orElseThrow(Rejected::unavailable);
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
            "generationAllowed", fields.stream().allMatch(ScalarInputs::supported) && approved(actor, revision) != null,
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

    private SortedMap<String,byte[]> publishedFiles(Actor actor, Revision revision) throws Exception {
        byte[] bytes = db.queryForObject("""
            select d.source_files from promarker_draft d join %s v
            using (tenant_id,stencil_id,serial)
            where v.tenant_id=? and v.subject_id=? and v.client_id=? and v.stencil_id=? and v.serial=?
              and v.source_pin=? and d.revision_sha256=v.source_pin
            """.formatted(visibility), byte[].class, actor.tenant(), actor.subject(), actor.client(), revision.id(),
            revision.serial(), revision.sourcePin());
        var files = StructuredContract.JSON.readValue(bytes,
            new com.fasterxml.jackson.core.type.TypeReference<TreeMap<String,byte[]>>() {});
        if (!revision.sourcePin().equals(StencilArchive.fingerprint(files))) throw Rejected.unavailable();
        return files;
    }

    private Optional<Loaded> load(Actor actor, Revision revision) {
        try {
            if (!revision.id().equals(StencilSource.canonical(revision.id()))) return Optional.empty();
            var files = revision.sourcePin() == null ? null : publishedFiles(actor, revision);
            var source = files == null ? StencilSource.resolve(revision.id(), revision.serial(), resolver) : null;
            try (var stream = files == null ? source.settings().getInputStream()
                    : new java.io.ByteArrayInputStream(files.get(StencilSource.SETTINGS))) {
                byte[] bytes = stream.readNBytes(65537);
                if (bytes.length > 65536 || !revision.hash().equals(HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bytes)))) return Optional.empty();
                var options = new LoaderOptions();
                options.setAllowDuplicateKeys(false);
                options.setMaxAliasesForCollections(0);
                var settings = new Yaml(options).loadAs(new java.io.ByteArrayInputStream(bytes), StencilSettingsYml.class);
                var config = settings.getStencil().getConfig();
                if (revision.id().equals(config.getId()) && revision.serial().equals(config.getSerial())
                        && (files != null || revision.name().equals(config.getName()))) {
                    var definition = settings.getStencil().getInputContract();
                    if (definition == null) return Optional.of(new Loaded(settings, null, files));
                    if (!settings.getInputs().isEmpty()) return Optional.empty();
                    var contract = files == null ? StructuredContract.load(source, revision.hash(), definition)
                        : StructuredContract.fromSnapshot(files, revision.hash(), definition);
                    return Optional.of(new Loaded(settings, contract, files));
                }
            }
        } catch (Exception unavailable) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
