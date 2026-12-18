package jp.vemi.mirel.apps.mste.mcp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.mirel.foundation.mcp.McpGateway.Tool;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/** Only curated, packaged samples. Never resolve user/standard overrides across tenants. */
public final class ProMarkerReadTools {
    private ProMarkerReadTools() {}

    public static List<Tool> catalog() {
        var samples = List.of(load("hello-world", "250913A"), load("python-boundary", "261218A"),
            load("springboot/spring-boot-service", "250101A"));
        return List.of(
            new Tool("promarker_search", "promarker:read", "Search bundled samples by ID or name",
                Map.of("query", false), (actor, args) -> {
                    String query = args.getOrDefault("query", "").toString().toLowerCase(Locale.ROOT);
                    return Map.of("stencils", samples.stream().map(Sample::summary)
                        .filter(row -> row.values().stream().anyMatch(v -> v.toLowerCase(Locale.ROOT).contains(query)))
                        .toList());
                }),
            new Tool("promarker_describe", "promarker:read", "Read one bundled sample revision",
                Map.of("id", true, "serial", true), (actor, args) -> samples.stream()
                    .filter(s -> s.summary().get("id").equals(args.get("id"))
                        && s.summary().get("serial").equals(args.get("serial")))
                    .map(Sample::describe).findFirst().orElseThrow(Rejected::unavailable)));
    }

    private record Sample(Map<String, String> summary, List<Map<String, Object>> inputs) {
        Map<String, Object> describe() {
            return Map.of("id", summary.get("id"), "serial", summary.get("serial"), "inputs", inputs);
        }
    }

    private static Sample load(String relative, String serial) {
        var resource = new ClassPathResource("promarker/stencil/samples/" +
            (relative.startsWith("springboot/") ? "" : "samples/") + relative + "/" + serial + "/stencil-settings.yml");
        try (var stream = resource.getInputStream()) {
            var settings = new Yaml(new LoaderOptions()).loadAs(stream, StencilSettingsYml.class);
            var config = settings.getStencil().getConfig();
            if (!serial.equals(config.getSerial()) || !("/samples/" + relative).equals(config.getId())) {
                throw new IllegalStateException("Unexpected sample revision");
            }
            return new Sample(Map.of("id", config.getId(), "name", config.getName(), "serial", serial),
                settings.getInputs());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
