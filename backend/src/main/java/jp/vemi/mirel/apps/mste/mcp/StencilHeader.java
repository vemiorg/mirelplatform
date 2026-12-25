package jp.vemi.mirel.apps.mste.mcp;

import java.io.StringReader;
import java.util.*;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.*;

/** Read the literal config only. Never construct application objects or evaluate templates on save. */
record StencilHeader(String id, String serial, String name, String useCase, List<String> tags) {
    static Optional<StencilHeader> read(String text) {
        if (text == null || text.length() > WorkingCopies.SOURCE_LIMIT) return Optional.empty();
        var limits = new LoaderOptions();
        limits.setCodePointLimit(WorkingCopies.SOURCE_LIMIT);
        limits.setMaxAliasesForCollections(0);
        limits.setNestingDepthLimit(40);
        try {
            var root = new Yaml(limits).compose(new StringReader(text));
            var config = get(get(root,"stencil"),"config");
            if (!(config instanceof MappingNode)) return Optional.empty();
            var tags = get(config,"tags") instanceof SequenceNode seq ? seq.getValue().stream()
                .map(StencilHeader::literal).filter(s -> !s.isBlank() && s.length() <= 64)
                .distinct().limit(32).toList() : List.<String>of();
            return Optional.of(new StencilHeader(literal(get(config,"id")), literal(get(config,"serial")),
                literal(get(config,"name")), literal(get(config,"useCase")), tags));
        } catch (org.yaml.snakeyaml.error.YAMLException invalid) {
            // Incomplete text may be saved privately. Confirmation still requires the isolated worker.
            return Optional.empty();
        }
    }
    private static Node get(Node node,String key) {
        if (node instanceof MappingNode map) {
            for (var pair : map.getValue())
                if (key.equals(literal(pair.getKeyNode()))) return pair.getValueNode();
        }
        return null;
    }
    private static String literal(Node node) {
        return node instanceof ScalarNode value && Tag.STR.equals(value.getTag()) ? value.getValue() : "";
    }
}
