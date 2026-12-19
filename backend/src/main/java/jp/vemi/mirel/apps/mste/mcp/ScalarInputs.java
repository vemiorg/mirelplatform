package jp.vemi.mirel.apps.mste.mcp;

import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.engine.StencilInputs;

/** Shared form validation, defaults and derived fields for previews and published generation. */
final class ScalarInputs {
    private ScalarInputs() {}

    static Map<String,Object> resolve(StencilSettingsYml settings, Map<?,?> supplied, boolean generate) {
        var values = new TreeMap<String,Object>();
        if (supplied == null || supplied.size() > 100) throw Rejected.invalidInputs();
        var allowed = new HashSet<String>();
        var derived = new HashSet<String>();
        for (var field : settings.getInputs()) {
            String id = (String) field.get("id");
            if (!supported(field)) throw Rejected.unsupportedInputs(id);
            if (field.containsKey("reference")) derived.add(id);
            else allowed.add(id);
        }
        var errors = new ArrayList<Map<String,String>>();
        for (var key : supplied.keySet()) {
            if (derived.contains(key)) errors.add(Map.of("field", (String) key, "code", "READ_ONLY"));
            else if (!allowed.contains(key)) errors.add(Map.of("code","UNKNOWN_FIELD"));
        }
        if (!errors.isEmpty()) throw Rejected.invalidInputs(errors);
        supplied.forEach((k,v) -> {
            if (!(v instanceof String s && s.length() <= 4096 || v instanceof Boolean
                    || v instanceof Number n && Double.isFinite(n.doubleValue()))) throw Rejected.invalidInputs();
            values.put((String) k, v);
        });
        for (var issue : StencilInputs.violations(settings, values))
            errors.add(Map.of("field", issue.field(), "code", issue.code()));
        if (!errors.isEmpty()) throw Rejected.invalidInputs(errors);
        if (!generate) return values;
        for (var field : settings.getInputs()) {
            if (field.get("reference") instanceof String ref && values.containsKey(ref))
                values.put((String)field.get("id"), values.get(ref));
        }
        return values;
    }

    static boolean supported(Map<String,Object> field) {
        var type = field.get("type");
        return type != null && !"file".equals(type) && !"password".equals(type);
    }
}
