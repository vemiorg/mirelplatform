package jp.vemi.ste.domain.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.web.util.UriUtils;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.framework.util.SanitizeUtil;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A physical revision. Settings, editor and renderer must use this same root. */
public record StencilSource(String root, ResourcePatternResolver resolver) {
    public static final String SETTINGS = "stencil-settings.yml";

    public static String canonical(String id) {
        if (id == null || id.isBlank() || id.endsWith("/") || id.contains("//"))
            throw new IllegalArgumentException("ステンシルIDが不正です");
        return SanitizeUtil.sanitizeCanonicalPath(id.startsWith("/") ? id : "/" + id);
    }

    public static Path safeResolve(Path root, String name) {
        if (name.isBlank() || name.contains("\\") || name.startsWith("/") || name.matches("^[a-zA-Z]:.*"))
            throw new IllegalArgumentException("不正な相対パスです");
        Path path = root;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("不正な相対パスです");
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) throw new IllegalArgumentException("リンクは使用できません");
        }
        return path;
    }

    private static List<String> roots(String id) {
        String name = canonical(id);
        List<String> roots = new ArrayList<>();
        for (String layer : new String[]{StorageConfig.getUserStencilDir(), StorageConfig.getStandardStencilDir(),
                StorageConfig.getSamplesStencilDir()}) {
            if (layer == null || layer.isBlank()) continue;
            if (layer.startsWith("classpath:")) {
                String base = layer.replaceFirst("/+$", "");
                roots.add(base + name);
                // Bundled samples historically use both /samples/<id> and /<id>.
                if (name.startsWith("/samples/")) roots.add(base + name.substring("/samples".length()));
            } else {
                roots.add(safeResolve(Path.of(layer).toAbsolutePath().normalize(), name.substring(1)).toUri()
                        .toASCIIString().replaceFirst("/$", ""));
            }
        }
        return roots;
    }

    public static List<String> versions(String id, ResourcePatternResolver resolver) throws IOException {
        Set<String> versions = new LinkedHashSet<>();
        for (String base : roots(id)) {
            if (!resolver.getResource(base + "/").exists()) continue;
            Set<String> layer = new TreeSet<>(Comparator.reverseOrder());
            for (Resource r : resolver.getResources(base + "/*/" + SETTINGS)) {
                String[] parts = r.getURL().getPath().split("/");
                String serial = parts[parts.length-2];
                if (TemplateEngineProcessor.isSerialNoVal(serial)) layer.add(serial);
            }
            versions.addAll(layer);
        }
        return List.copyOf(versions);
    }

    public static StencilSource resolve(String id, String serial, ResourcePatternResolver resolver) throws IOException {
        if (!TemplateEngineProcessor.isSerialNoVal(serial)) throw new IllegalArgumentException("不正な版番号です");
        for (String base : roots(id)) {
            var source = new StencilSource(base + "/" + serial + "/", resolver);
            if (base.startsWith("file:")) safeResolve(Path.of(java.net.URI.create(base)), serial + "/" + SETTINGS);
            if (source.settings().exists()) return source;
        }
        throw new java.io.FileNotFoundException("ステンシル定義が見つかりません: " + id + "/" + serial);
    }

    public Resource settings() {
        return resolver.getResource(root + SETTINGS);
    }

    public Map<String,Resource> files() throws IOException {
        Map<String,Resource> result = new TreeMap<>();
        String url = settings().getURL().toExternalForm();
        String prefix = url.substring(0, url.length() - SETTINGS.length());
        for (Resource r : resolver.getResources(root + "**")) {
            if (!r.isReadable()) continue;
            String full = r.getURL().toExternalForm();
            if (!full.startsWith(prefix)) throw new IOException("版の外にあるファイルです");
            String relative = UriUtils.decode(full.substring(prefix.length()), UTF_8);
            if (root.startsWith("file:")) safeResolve(Path.of(java.net.URI.create(root)), relative);
            if (result.putIfAbsent(relative, r) != null) throw new IOException("重複したファイル: " + relative);
        }
        return result;
    }
}
