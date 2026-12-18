package jp.vemi.ste.domain.engine;

import java.util.*;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;

/** Only declared elements are inputs. Parent domains may contain unrelated definitions. */
public final class StencilInputs {
    public static List<String> validate(StencilSettingsYml settings, Map<String,Object> values) {
        if (settings.getStencil().getInputContract() != null)
            return List.of("構造化入力用の API を使用してください。");
        List<String> errors = new ArrayList<>();
        for (var field : settings.getInputs()) {
            String id = (String) field.get("id");
            if (id == null || field.containsKey("reference")) continue;
            Map<?,?> rule = field.get("validation") instanceof Map<?,?> m ? m : Map.of();
            String label = String.valueOf(field.getOrDefault("name", id));
            boolean required = rule.get("required") instanceof Boolean b ? b : rule.isEmpty() && !Boolean.TRUE.equals(field.get("nullable"));
            if (!values.containsKey(id) && field.get("value") != null) values.put(id, field.get("value"));
            Object raw = values.get(id);
            if (raw == null || raw instanceof String str && str.isBlank()) {
                if (required) errors.add("Required value: " + label);
                else values.put(id, "");
                continue;
            }
            String value = raw.toString();
            boolean valid = switch (String.valueOf(field.get("type"))) {
                case "text", "string", "textarea", "file", "select", "password" -> raw instanceof String;
                case "number" -> value.matches("[+-]?[0-9]+([.][0-9]+)?");
                case "boolean" -> raw instanceof Boolean || Set.of("true","false").contains(value);
                default -> true;
            };
            if (valid && "number".equals(field.get("type"))) {
                var number = new java.math.BigDecimal(value);
                if (rule.get("minLength") instanceof Number n && number.compareTo(new java.math.BigDecimal(n.toString())) < 0) valid = false;
                if (rule.get("maxLength") instanceof Number n && number.compareTo(new java.math.BigDecimal(n.toString())) > 0) valid = false;
            } else {
                if (rule.get("minLength") instanceof Number n && value.length() < n.intValue()) valid = false;
                if (rule.get("maxLength") instanceof Number n && n.intValue() > 0 && value.length() > n.intValue()) valid = false;
            }
            if (rule.get("pattern") instanceof String re && !java.util.regex.Pattern.compile(re).matcher(value).find()) valid = false;
            if (field.get("options") instanceof List<?> options && !options.isEmpty()
                    && options.stream().noneMatch(o -> value.equals(String.valueOf(o instanceof Map<?,?> m ? m.get("value") : o))))
                valid = false;
            if (!valid) errors.add(label + ": " + (rule.get("errorMessage") == null ? "入力値が不正です" : rule.get("errorMessage")));
        }
        return errors;
    }
}
