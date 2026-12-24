package jp.vemi.ste.domain.dto.yml;

import java.io.InputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.Map;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.*;
import org.yaml.snakeyaml.reader.UnicodeReader;

/** Stencil YAML is data, not a request to construct arbitrary Java objects. */
public final class StencilSettingsReader {
    // Fixed DTO binding, without polymorphic/default typing.
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private StencilSettingsReader() {}

    public static StencilSettingsYml read(InputStream input) {
        return read(input, new LoaderOptions());
    }

    public static StencilSettingsYml read(InputStream input, LoaderOptions options) {
        // Preserve the reader's BOM handling, with a bounded UTF-16 buffer before safe parsing.
        Reader reader = new UnicodeReader(input);
        int limit = Math.multiplyExact(options.getCodePointLimit(), 2);
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[4096];
        try {
            for (int n; (n = reader.read(buffer)) != -1;) {
                if (text.length() + n > limit)
                    throw new IllegalArgumentException("ステンシル設定が長すぎます");
                text.append(buffer, 0, n);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return read(text.toString(), options);
    }

    public static StencilSettingsYml read(String input) {
        return read(input, new LoaderOptions());
    }

    private static StencilSettingsYml read(String input, LoaderOptions options) {
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        // Data-only construction is separate from the lexical node inspection. The standard
        // SafeConstructor rejects custom Java tags, duplicate keys and collection aliases.
        Object data = new Yaml(new SafeConstructor(options)).load(input);
        if (data == null) return null;
        options.setMergeOnCompose(true); // Preserve the effective scalar of an inline YAML merge.
        Node document = new Yaml(new SafeConstructor(options)).compose(new StringReader(input));
        if (!(data instanceof Map<?, ?> root)) throw new IllegalArgumentException("ステンシル設定はマッピングが必要です");
        if (root.get("stencil") instanceof Map<?, ?> stencil) {
            // SnakeYAML historically bound typed String fields to the original scalar spelling,
            // and extension maps to parsed YAML values. Restore the typed lexical values only.
            Node stencilNode = field(document, "stencil");
            Node config = field(stencilNode, "config");
            restoreStrings(config, stencil.get("config"));
            if (stencil.get("config") instanceof Map<?, ?> configMap)
                restoreStringList(field(config, "tags"), configMap.get("tags"));
            restoreStrings(field(stencilNode, "codeInfo"), stencil.get("codeInfo"));
            restoreStores(field(stencilNode, "store"), stencil.get("store"));
        }
        var settings = MAPPER.convertValue(data, StencilSettingsYml.class);
        preserveUntypedFields(root, settings);
        return settings;
    }

    private static Node field(Node node, String name) {
        if (node instanceof MappingNode mapping) {
            for (var pair : mapping.getValue())
                if (pair.getKeyNode() instanceof ScalarNode k && name.equals(k.getValue()))
                    return pair.getValueNode();
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void restoreStrings(Node node, Object value) {
        if (node instanceof MappingNode mapping && value instanceof Map<?, ?> map) {
            var data = (Map<Object, Object>) map;
            for (var pair : mapping.getValue()) {
                if (pair.getKeyNode() instanceof ScalarNode k && pair.getValueNode() instanceof ScalarNode s
                        && data.get(k.getValue()) != null) {
                    data.put(k.getValue(), s.getValue());
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void restoreStringList(Node node, Object value) {
        if (node instanceof SequenceNode sequence && value instanceof List<?> list) {
            var data = (List<Object>) list;
            for (int i = 0; i < data.size(); i++)
                if (data.get(i) != null && sequence.getValue().get(i) instanceof ScalarNode s)
                    data.set(i, s.getValue());
        }
    }

    private static void restoreStores(Node node, Object value) {
        if (node instanceof SequenceNode sequence && value instanceof List<?> stores) {
            for (int i = 0; i < stores.size(); i++) {
                Node store = sequence.getValue().get(i);
                restoreStrings(store, stores.get(i));
                if (stores.get(i) instanceof Map<?, ?> map && map.get("items") instanceof List<?> items
                        && field(store, "items") instanceof SequenceNode itemNodes)
                    for (int j = 0; j < items.size(); j++) restoreStrings(itemNodes.getValue().get(j), items.get(j));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void preserveUntypedFields(Map<?, ?> root, StencilSettingsYml settings) {
        if (root.get("stencil") instanceof Map<?, ?> stencil && settings.getStencil() != null) {
            var target = settings.getStencil();
            target.setInputContract((Map<String, Object>) stencil.get("inputContract"));
            target.setDataElement((List<Map<String, Object>>) stencil.get("dataElement"));
            target.setDataDomain((List<Map<String, Object>>) stencil.get("dataDomain"));
        }
    }
}
