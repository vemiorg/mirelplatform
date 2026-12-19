package jp.vemi.ste.domain.engine;

import java.math.BigDecimal;
import java.util.*;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;

/** Only declared elements are inputs. Parent domains may contain unrelated definitions. */
public final class StencilInputs {
    /** Keep display text local to the Web API. It may contain private labels or custom messages. */
    public record Violation(String field, String code, String message) {}

    public static Map<?,?> rules(Map<String,Object> field) {
        return field.get("validation") instanceof Map<?,?> rules ? rules : Map.of();
    }

    public static boolean required(Map<String,Object> field) {
        var rule = rules(field);
        return rule.get("required") instanceof Boolean b ? b : rule.isEmpty() && !Boolean.TRUE.equals(field.get("nullable"));
    }

    public static List<String> validate(StencilSettingsYml settings, Map<String,Object> values) {
        if (settings.getStencil().getInputContract() != null)
            return List.of("構造化入力用の API を使用してください。");
        return violations(settings, values).stream().map(Violation::message).toList();
    }

    public static List<Violation> violations(StencilSettingsYml settings, Map<String,Object> values) {
        var errors = new ArrayList<Violation>();
        for (var field : settings.getInputs()) {
            String id = (String) field.get("id");
            if (id == null || field.containsKey("reference")) continue;
            var rule = rules(field);
            String label = String.valueOf(field.getOrDefault("name", id));
            if (!values.containsKey(id) && field.get("value") != null) values.put(id, field.get("value"));
            Object raw = values.get(id);
            if (raw == null || raw instanceof String str && str.isBlank()) {
                if (required(field)) errors.add(new Violation(id, "REQUIRED", "Required value: " + label));
                else values.put(id, "");
                continue;
            }
            String code = violation(field, rule, raw);
            if (code != null) errors.add(new Violation(id, code,
                label + ": " + (rule.get("errorMessage") == null ? "入力値が不正です" : rule.get("errorMessage"))));
        }
        return errors;
    }

    private static String violation(Map<String,Object> field, Map<?,?> rule, Object raw) {
        String value = raw.toString();
        boolean valid = switch (String.valueOf(field.get("type"))) {
            case "text", "string", "textarea", "file", "select", "password" -> raw instanceof String;
            case "number" -> value.matches("[+-]?[0-9]+([.][0-9]+)?");
            case "boolean" -> raw instanceof Boolean || Set.of("true","false").contains(value);
            default -> true;
        };
        if (!valid) return "TYPE_MISMATCH";
        if ("number".equals(field.get("type"))) {
            var number = new BigDecimal(value);
            if (rule.get("minLength") instanceof Number n && number.compareTo(new BigDecimal(n.toString())) < 0)
                return "BELOW_MINIMUM";
            if (rule.get("maxLength") instanceof Number n && number.compareTo(new BigDecimal(n.toString())) > 0)
                return "ABOVE_MAXIMUM";
        } else {
            if (rule.get("minLength") instanceof Number n && value.length() < n.intValue()) return "TOO_SHORT";
            if (rule.get("maxLength") instanceof Number n && n.intValue() > 0 && value.length() > n.intValue())
                return "TOO_LONG";
        }
        if (rule.get("pattern") instanceof String re && !java.util.regex.Pattern.compile(re).matcher(value).find())
            return "PATTERN_MISMATCH";
        if (field.get("options") instanceof List<?> options && !options.isEmpty()
                && options.stream().noneMatch(o -> value.equals(String.valueOf(o instanceof Map<?,?> m ? m.get("value") : o))))
            return "INVALID_OPTION";
        return null;
    }
}
