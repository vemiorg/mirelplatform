package jp.vemi.mirel.apps.mste.mcp;

import java.io.IOException;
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
    public PublishedStencils(JdbcOperations db) { this(db, false); }
    public PublishedStencils(JdbcOperations db, boolean generation) {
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
            new Tool("promarker_validate", READ, "Validate inputs without rendering",
                Map.of("id", true, "serial", true, "inputs", false), (a, args) -> process(a, args, false))));
        if (generation) tools.add(new Tool("promarker_generate", GENERATE,
            "Validate and return a ZIP without installing any files",
            Map.of("id", true, "serial", true, "inputs", false), (a, args) -> process(a, args, true)));
        return List.copyOf(tools);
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

    private Map<String,Object> process(Actor actor, Map<String,Object> args, boolean generate) {
        var revision = revision(actor, args);
        var settings = load(revision).orElseThrow(Rejected::unavailable);
        var values = new TreeMap<String,Object>();
        var supplied = (Map<?,?>) args.getOrDefault("inputs", Map.of());
        var allowed = new HashSet<String>();
        for (var field : settings.getInputs()) {
            if ("file".equals(field.get("type")) || "password".equals(field.get("type")) || field.get("type") == null)
                throw Rejected.unsupportedInputs();
            if (field.containsKey("reference")) continue;
            allowed.add((String) field.get("id"));
        }
        if (!allowed.containsAll(supplied.keySet())) throw Rejected.invalidInputs();
        supplied.forEach((k,v) -> values.put((String) k, v));
        if (!StencilInputs.validate(settings, values).isEmpty()) throw Rejected.invalidInputs();
        if (!generate) return Map.of("id", revision.id(), "serial", revision.serial(), "valid", true);
        String hash = db.queryForObject("select revision_sha256" + OWNER +
            " and stencil_id=? and serial=? and settings_sha256=?", String.class, actor.tenant(), actor.subject(),
            actor.client(), revision.id(), revision.serial(), revision.hash());
        if (hash == null) throw Rejected.unavailable();
        for (var field : settings.getInputs()) {
            if (field.get("reference") instanceof String ref && values.containsKey(ref))
                values.put((String)field.get("id"), values.get(ref));
        }
        try {
            var source = StencilSource.resolve(revision.id(), revision.serial(), resolver);
            var result = new HashMap<>(StencilArchive.render(source, hash, revision.hash(), values));
            result.put("id", revision.id());
            result.put("serial", revision.serial());
            return result;
        } catch (Exception invalid) {
            throw Rejected.unavailable();
        }
    }

    private Map<String,Object> describe(Actor actor, Map<String,Object> args) {
        var revision = revision(actor, args);
        var settings = load(revision).orElseThrow(Rejected::unavailable);
        // Do not expose defaults, store contents, templates or arbitrary extension fields.
        var inputs = settings.getInputs().stream().map(field -> {
            var view = new LinkedHashMap<String,Object>();
            for (String key : List.of("id", "name", "type"))
                if (field.get(key) instanceof String value) view.put(key, value);
            if (field.get("validation") instanceof Map<?,?> rules && rules.get("required") instanceof Boolean required)
                view.put("validation", Map.of("required", required));
            return view;
        }).toList();
        return Map.of("id", revision.id(), "serial", revision.serial(), "inputs", inputs);
    }

    private Optional<StencilSettingsYml> load(Revision revision) {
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
                        && revision.name().equals(config.getName())) return Optional.of(settings);
            }
        } catch (IOException | IllegalArgumentException | org.yaml.snakeyaml.error.YAMLException unavailable) {
            return Optional.empty();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return Optional.empty();
    }
}
