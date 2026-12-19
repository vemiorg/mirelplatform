package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.engine.StencilInputs;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/** Single stdin/stdout exchange. No Spring context, catalog, storage resolver or credentials. */
public final class DraftWorker {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private record Request(SortedMap<String,byte[]> files, String stencilSha256, Map<String,Object> inputs) {}

    public static void main(String[] args) throws Exception {
        var raw = System.in.readNBytes(2097153);
        try {
            var result = new TreeMap<>(run(raw));
            result.put("requestSha256", StencilArchive.hash(raw));
            JSON.writeValue(System.out, result);
        } catch (Exception e) {
            // Never leak settings, source excerpts or input values through exception messages.
            String code = e instanceof Rejected ? e.getMessage() : "invalid_draft";
            JSON.writeValue(System.out, Map.of("error", code));
        }
    }

    static Map<String,Object> run(byte[] raw) throws Exception {
        if (raw.length > 2097152) throw Rejected.unavailable();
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
            if (!name.equals("stencil-settings.yml") &&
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
        var spec = new Yaml(options).loadAs(new ByteArrayInputStream(settings), StencilSettingsYml.class);
        var config = spec.getStencil().getConfig();
        if (!config.getId().matches("(/[a-zA-Z0-9_-]+)+") || !config.getSerial().matches("[0-9]{6}[A-Z]"))
            throw Rejected.unavailable();
        var model = new TreeMap<>(request.inputs());
        var fields = spec.getInputs();
        var allowed = new HashSet<String>();
        for (var field : fields) {
            if (!Set.of("text","textarea","string","boolean","number","select").contains(field.get("type")))
                throw Rejected.unsupportedInputs();
            if (!field.containsKey("reference")) allowed.add((String)field.get("id"));
        }
        if (model.size() > 100 || !allowed.containsAll(model.keySet()) ||
            !StencilInputs.validate(spec, model).isEmpty()) throw Rejected.invalidInputs();
        for (var value : model.values()) {
            if (!(value instanceof String s && s.length() <= 4096 || value instanceof Boolean ||
                    value instanceof Number n && Double.isFinite(n.doubleValue()))) throw Rejected.invalidInputs();
        }
        for (var field : fields) {
            if (field.get("reference") instanceof String ref && model.containsKey(ref))
                model.put((String)field.get("id"), model.get(ref));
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
