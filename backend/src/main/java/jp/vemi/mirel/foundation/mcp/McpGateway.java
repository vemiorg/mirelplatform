package jp.vemi.mirel.foundation.mcp;

import java.util.*;
import java.util.function.*;
import jp.vemi.mirel.foundation.feature.TenantContext;

/** Tools run without access to the client filesystem. An Actor is supplied by the authentication boundary, never by tool arguments. */
public final class McpGateway {
    public record Actor(String subject, String tenant, String client, Set<String> scopes) {
        public Actor {
            if (subject.isBlank() || tenant.isBlank() || client.isBlank()) throw new IllegalArgumentException();
            scopes = Set.copyOf(scopes);
        }
    }

    public record Tool(String name, String scope, String description, Map<String, Boolean> required,
                       BiFunction<Actor, Map<String, Object>, Map<String, Object>> execute) {
        public Tool {
            if (!name.matches("[a-z][a-z0-9_]{0,63}") || scope.isBlank()) throw new IllegalArgumentException();
            required = Map.copyOf(required);
            Objects.requireNonNull(execute);
        }

        public Map<String, Object> descriptor() {
            var properties = new TreeMap<String, Object>();
            required.keySet().forEach(key -> properties.put(key, switch (key) {
                case "inputs" -> Map.of("type", "object", "maxProperties", 100);
                case "bindings" -> Map.of("type", "array", "minItems", 1, "maxItems", 1,
                    "items", Map.of("type", "object"));
                default -> Map.of("type", "string", "maxLength", 256);
            }));
            return Map.of("name", name, "description", description,
                "inputSchema", Map.of("type", "object", "properties", properties, "additionalProperties", false,
                    "required", required.keySet().stream().filter(required::get).sorted().toList()),
                "outputSchema", Map.of("type", "object"),
                "annotations", Map.of("readOnlyHint", true));
        }

        private Map<String, Object> validate(Map<?, ?> arguments) {
            var result = new HashMap<String, Object>();
            arguments.forEach((key, value) -> {
                if (!(key instanceof String field) || !required.containsKey(field)) throw new Rejected("invalid");
                boolean valid = switch (field) {
                    case "inputs" -> value instanceof Map<?,?> inputs && inputs.size() <= 100;
                    case "bindings" -> value instanceof List<?> list && list.size() == 1 && list.getFirst() instanceof Map<?,?>;
                    default -> value instanceof String text && text.length() <= 256;
                };
                if (!valid) throw new Rejected("invalid");
                result.put(field, value);
            });
            required.forEach((key, mandatory) -> {
                if (mandatory && result.getOrDefault(key, "").toString().isBlank()) throw new Rejected("invalid");
            });
            return Map.copyOf(result);
        }
    }

    public record Event(UUID requestId, String subject, String tenant, String client,
                        String operation, String outcome, long nanos) {}

    public static final class Rejected extends RuntimeException {
        private final List<Map<String,String>> diagnostics;
        private final String detailKey;
        private Rejected(String outcome) { this(outcome, List.of()); }
        private Rejected(String outcome, List<Map<String,String>> diagnostics) {
            this(outcome, "diagnostics", diagnostics);
        }
        private Rejected(String outcome, String detailKey, List<Map<String,String>> details) {
            super(outcome);
            this.detailKey = detailKey;
            this.diagnostics = List.copyOf(details);
        }
        public static Rejected invalidInputs(List<Map<String,String>> errors) {
            return new Rejected("invalid_inputs", "errors", errors);
        }
        public static Rejected unsupportedInputs(String field) {
            return new Rejected("unsupported_inputs", "errors", List.of(Map.of("field", field, "code", "UNSUPPORTED_TYPE")));
        }
        public static Rejected input(String code, String pointer, String cell) {
            var problem = new LinkedHashMap<String,String>();
            problem.put("code", code);
            problem.put("pointer", pointer);
            if (cell != null) problem.put("cell", cell);
            return new Rejected("invalid_inputs", List.of(Map.copyOf(problem)));
        }
        public Map<String,Object> body() {
            return diagnostics.isEmpty() ? Map.of("valid", false, "error", getMessage())
                : Map.of("valid", false, "error", getMessage(), detailKey, diagnostics);
        }
        public static Rejected invalidInputs() { return new Rejected("invalid_inputs"); }
        public static Rejected unsupportedInputs() { return new Rejected("unsupported_inputs"); }
        public static Rejected unavailable() { return new Rejected("unavailable"); }
    }

    private final Map<String, Tool> catalog = new TreeMap<>();
    private final BiPredicate<Actor, Tool> policy;
    public interface Audit extends Consumer<Event> {
        default void begin(Event event) {}
    }
    private final Audit audit;

    public McpGateway(List<Tool> tools, BiPredicate<Actor, Tool> policy, Audit audit) {
        this.policy = Objects.requireNonNull(policy);
        this.audit = Objects.requireNonNull(audit);
        for (Tool tool : tools) {
            if (catalog.putIfAbsent(tool.name(), tool) != null) throw new IllegalArgumentException("duplicate tool");
        }
    }

    private boolean permitted(Actor actor, Tool tool) {
        return actor.scopes().contains(tool.scope()) && policy.test(actor, tool);
    }

    public List<Map<String, Object>> list(Actor actor) {
        return audited(actor, "tools/list", () -> catalog.values().stream()
            .filter(tool -> permitted(actor, tool)).map(Tool::descriptor).toList());
    }

    public Map<String, Object> call(Actor actor, String name, Map<?, ?> arguments) {
        var tool = catalog.get(name);
        return audited(actor, tool == null ? "unknown" : tool.name(), () -> {
            if (tool == null || !permitted(actor, tool)) throw new Rejected("denied");
            return tool.execute().apply(actor, tool.validate(arguments));
        });
    }

    <T> T audited(Actor actor, String operation, Supplier<T> action) {
        long start = System.nanoTime();
        UUID requestId = UUID.randomUUID();
        audit.begin(new Event(requestId, actor.subject(), actor.tenant(), actor.client(), operation, "started", 0));
        String previous = TenantContext.getTenantId();
        String outcome = "failed";
        try {
            TenantContext.setTenantId(actor.tenant());
            T result = action.get();
            outcome = "success";
            return result;
        } catch (Rejected e) {
            outcome = e.getMessage();
            throw e;
        } catch (RuntimeException e) {
            throw new Rejected("failed");
        } finally {
            if (previous == null) TenantContext.clear();
            else TenantContext.setTenantId(previous);
            audit.accept(new Event(requestId, actor.subject(), actor.tenant(), actor.client(),
                operation, outcome, System.nanoTime() - start));
        }
    }
}
