package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.networknt.schema.*;
import com.networknt.schema.path.PathType;
import java.util.*;
import java.util.function.BiConsumer;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.engine.StencilSource;

/** Schema and rules from one revision. Drafts are evaluated only in the isolated worker. */
final class StructuredContract {
    static final ObjectMapper JSON = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    // NetworkNT 3 uses Jackson 3. Keep the existing strict Jackson 2 contract at the
    // application boundary and pass its serialized JSON to the validator's parser.
    private static final SchemaRegistry REGISTRY = SchemaRegistry.withDefaultDialect(
        SpecificationVersion.DRAFT_2020_12, builder -> builder.schemaRegistryConfig(
            SchemaRegistryConfig.builder().pathType(PathType.JSON_POINTER).build()));
    private static final Set<String> KEYWORDS = Set.of("type", "properties", "required", "additionalProperties",
        "items", "minItems", "maxItems", "uniqueItems", "minLength", "maxLength", "pattern", "minimum",
        "maximum", "enum", "const", "allOf", "not", "if", "then", "else", "description", "title", "$schema");
    private static final Set<String> RESERVED = Set.of("__proto__", "constructor", "prototype",
        "dictionaryMetaData", "stencilCanonicalName", "serialNo", "stencilCategoy");

    final JsonNode schema;
    final JsonNode rules;
    final JsonNode mappings;
    final String pin, settingsHash;
    private final Schema validator;

    static StructuredContract load(StencilSource source, String settingsHash, Map<String,Object> declaration)
            throws Exception {
        return fromSnapshot(StencilArchive.snapshot(source, settingsHash), settingsHash, declaration);
    }

    static StructuredContract fromSnapshot(SortedMap<String,byte[]> files, String settingsHash,
                                           Map<String,Object> declaration) throws Exception {
        if (!Integer.valueOf(1).equals(declaration.get("schemaVersion"))
                || !"schema.json".equals(declaration.get("schema"))) throw Rejected.unavailable();
        byte[] bytes = files.get("schema.json");
        if (bytes == null || bytes.length > 65536 || !StencilArchive.hash(bytes).equals(declaration.get("schemaSha256"))
                || files.keySet().stream().noneMatch(n -> n.startsWith("files/"))) throw Rejected.unavailable();
        return new StructuredContract(StencilArchive.fingerprint(files), settingsHash,
            JSON.readTree(bytes), JSON.valueToTree(declaration));
    }

    private StructuredContract(String pin, String settingsHash, JsonNode schema, JsonNode declaration) {
        this.pin = pin;
        this.settingsHash = settingsHash;
        this.schema = schema;
        this.rules = declaration.has("rules") ? declaration.get("rules") : JSON.createArrayNode();
        this.mappings = declaration.has("mappings") ? declaration.get("mappings") : JSON.createObjectNode();
        if (!rules.isArray() || rules.size() > 32 || !mappings.isObject()
                || !"object".equals(schema.path("type").asText()) || !schema.path("properties").isObject())
            throw Rejected.unavailable();
        inspect(schema, 0);
        mappings.fields().forEachRemaining(entry -> {
            if (!entry.getKey().matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}")) throw Rejected.unavailable();
            WorkbookInput.check(entry.getValue(),schema);
        });
        for (var rule : rules) {
            if (rule.size() == 1 && rule.has("unique")) checkPath(rule.path("unique").asText());
            else if (rule.size() == 2 && rule.has("source") && rule.has("target")) {
                checkPath(rule.path("source").asText());
                checkPath(rule.path("target").asText());
            } else throw Rejected.unavailable();
        }
        validator = REGISTRY.getSchema(schema.toString(), InputFormat.JSON);
    }

    private static void inspect(JsonNode node, int depth) {
        if (!node.isObject() || depth > 16) throw Rejected.unavailable();
        if (node.has("$schema") && (depth != 0 ||
                !"https://json-schema.org/draft/2020-12/schema".equals(node.get("$schema").asText())))
            throw Rejected.unavailable();
        var type = node.path("type");
        if (type.isArray()) {
            if (type.isEmpty()) throw Rejected.unavailable();
            for (var option : type)
                if (!Set.of("string","null","integer","number","boolean").contains(option.asText()))
                    throw Rejected.unavailable();
        }
        if ("object".equals(type.asText()) && (!node.path("properties").isObject()
                || !node.path("additionalProperties").isBoolean())) throw Rejected.unavailable();
        if ("array".equals(type.asText()) && !node.path("items").isObject()) throw Rejected.unavailable();
        node.fields().forEachRemaining(field -> {
            String key = field.getKey();
            JsonNode value = field.getValue();
            if (!KEYWORDS.contains(key)) throw Rejected.unavailable();
            switch (key) {
                case "properties" -> value.fields().forEachRemaining(p -> {
                    if (!p.getKey().matches("[a-zA-Z][a-zA-Z0-9_]{0,63}") || RESERVED.contains(p.getKey()))
                        throw Rejected.unavailable();
                    inspect(p.getValue(), depth + 1);
                });
                case "additionalProperties" -> {
                    if (!value.isBoolean() || value.asBoolean()) throw Rejected.unavailable();
                }
                case "items", "not", "if", "then", "else" -> inspect(value, depth + 1);
                case "allOf" -> value.forEach(item -> inspect(item, depth + 1));
                default -> { }
            }
        });
    }

    private void checkPath(String path) {
        if (!path.startsWith("/")) throw Rejected.unavailable();
        JsonNode current = schema;
        for (String part : path.substring(1).split("/", -1)) {
            current = "*".equals(part) ? current.path("items") : current.path("properties").path(part);
            if (!current.isObject()) throw Rejected.unavailable();
        }
    }

    static void bound(Object value, int depth) {
        if (value instanceof Map<?,?> map) {
            if (depth > 8 || map.size() > 100) throw problem("limit");
            map.forEach((key, child) -> {
                if (!(key instanceof String name) || name.length() > 128 || RESERVED.contains(name))
                    throw problem("invalid_name");
                bound(child, depth + 1);
            });
        } else if (value instanceof List<?> list) {
            if (depth > 8 || list.size() > 2000) throw problem("limit");
            list.forEach(item -> bound(item, depth + 1));
        } else if (value instanceof String s && s.codePointCount(0, s.length()) > 4096
                || value instanceof Number n && !Double.isFinite(n.doubleValue())) throw problem("limit");
    }

    static Rejected problem(String code) { return Rejected.input(code, "", null); }

    void validate(Map<String,Object> model, Map<String,String> locations) {
        bound(model, 0);
        JsonNode tree = JSON.valueToTree(model);
        for (var error : validator.validate(tree.toString(), InputFormat.JSON)) {
            String path = error.getInstanceLocation().toString();
            if ("required".equals(error.getKeyword()) && error.getProperty() != null) path += "/" + error.getProperty();
            throw Rejected.input(error.getKeyword(), path, locations.get(path));
        }
        for (JsonNode rule : rules) {
            var keys = new HashSet<JsonNode>();
            boolean unique = rule.has("unique");
            walk(tree, rule.get(unique ? "unique" : "target").asText(), (path, value) -> {
                if (!keys.add(value)) throw Rejected.input("duplicate", path, locations.get(path));
            });
            if (!unique) walk(tree, rule.get("source").asText(), (path, value) -> {
                if (!keys.contains(value)) throw Rejected.input("reference", path, locations.get(path));
            });
        }
    }

    private static void walk(JsonNode root, String path, BiConsumer<String,JsonNode> visit) {
        walk(root, path.substring(1).split("/"), 0, "", visit);
    }

    private static void walk(JsonNode node, String[] path, int i, String pointer, BiConsumer<String,JsonNode> visit) {
        if (node == null) return;
        if (i == path.length) visit.accept(pointer, node);
        else if (path[i].equals("*")) {
            for (int n = 0; n < node.size(); n++) walk(node.get(n), path, i+1, pointer+"/"+n, visit);
        } else walk(node.get(path[i]), path, i+1, pointer+"/"+path[i], visit);
    }
}
