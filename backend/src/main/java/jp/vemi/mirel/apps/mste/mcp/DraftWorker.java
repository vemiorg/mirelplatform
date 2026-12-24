package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import org.yaml.snakeyaml.LoaderOptions;

/** Single stdin/stdout exchange. No Spring context, catalog, storage resolver or credentials. */
public final class DraftWorker {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    // 8 MiB workbook encoded as Base64 plus a 1 MiB revision and JSON framing.
    public static final int REQUEST_LIMIT = 14 * 1024 * 1024;
    private record Workbook(String mapping, Map<String,Object> selector, String sha256, byte[] content) {}
    private record Request(SortedMap<String,byte[]> files, String stencilSha256, Map<String,Object> inputs,
                           Workbook workbook) {}

    public static void main(String[] args) throws Exception {
        var raw = System.in.readNBytes(REQUEST_LIMIT + 1);
        try {
            var result = new TreeMap<>(run(raw));
            result.put("requestSha256", StencilArchive.hash(raw));
            JSON.writeValue(System.out, result);
        } catch (Exception e) {
            // Never leak settings, source excerpts or input values through exception messages.
            JSON.writeValue(System.out, e instanceof Rejected r ? r.body() : Map.of("error", "invalid_draft"));
        }
    }

    static Map<String,Object> run(byte[] raw) throws Exception {
        if (raw.length > REQUEST_LIMIT) throw Rejected.unavailable();
        var request = JSON.readValue(raw, Request.class);
        var files = request.files();
        if (files.size() < 2 || files.size() > 128) throw Rejected.unavailable();
        var settings = files.get("stencil-settings.yml");
        if (settings == null || settings.length > 65536) throw Rejected.unavailable();
        var paths = new HashSet<String>();
        int remaining = 1048576;
        for (var file : files.entrySet()) {
            var name = file.getKey();
            StencilArchive.checkPath(name, paths);
            if (!name.equals("stencil-settings.yml") && !name.equals("schema.json") &&
                    (!name.startsWith("files/") || !name.endsWith(".ftl") || name.contains("/.")))
                throw Rejected.unavailable();
            remaining -= file.getValue().length;
            if (remaining < 0) throw Rejected.unavailable();
        }
        String digest = StencilArchive.fingerprint(files);
        if (!digest.equals(request.stencilSha256())) throw Rejected.unavailable();

        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        var spec = StencilSettingsReader.read(new ByteArrayInputStream(settings), options);
        var config = spec.getStencil().getConfig();
        if (!config.getId().matches("(/[a-zA-Z0-9_-]+)+") || !config.getSerial().matches("[0-9]{6}[A-Z]"))
            throw Rejected.unavailable();
        var declaration = spec.getStencil().getInputContract();
        Map<String,Object> model;
        if (declaration == null) {
            if (request.workbook() != null || files.containsKey("schema.json")) throw Rejected.unsupportedInputs();
            for (var field : spec.getInputs())
                if (!Set.of("text","textarea","string","boolean","number","select").contains(field.get("type")))
                    throw Rejected.unsupportedInputs();
            model = ScalarInputs.resolve(spec, request.inputs(), true);
        } else {
            if (!spec.getInputs().isEmpty()) throw Rejected.unsupportedInputs();
            var contract = StructuredContract.fromSnapshot(files, StencilArchive.hash(settings), declaration);
            if (request.inputs() == null) throw StructuredContract.problem("required");
            model = new TreeMap<>(request.inputs());
            var cells = new HashMap<String,String>();
            Workbook workbook = request.workbook();
            if (workbook != null) {
                var mapping = contract.mappings.path(workbook.mapping());
                if (!mapping.path("upload").asBoolean(false)) throw StructuredContract.problem("mapping");
                WorkbookInput.checkSelector(mapping, workbook.selector());
                if (workbook.content() == null || !StencilArchive.hash(workbook.content()).equals(workbook.sha256()))
                    throw StructuredContract.problem("digest");
                WorkbookInput.read(workbook.content(), mapping).bind(workbook.selector(), model, cells);
            }
            contract.validate(model, cells);
        }
        var outputs = StencilArchive.renderText(files, model);
        var manifest = new ArrayList<Map<String,String>>();
        for (var output : outputs.entrySet())
            manifest.add(Map.of("path",output.getKey(),"sha256",
                StencilArchive.hash(output.getValue().getBytes(StandardCharsets.UTF_8))));
        return Map.of("mode","draft", "id",config.getId(), "serial",config.getSerial(),
            "stencilSha256",digest, "files",manifest, "outputs",outputs);
    }
}
