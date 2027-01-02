package jp.vemi.ste.domain.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.web.util.UriUtils;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.framework.util.SanitizeUtil;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A physical revision. Settings, editor and renderer must use this same root. */
public record StencilSource(String root, ResourcePatternResolver resolver, DurableStencilLayer.Revision durable) {
    public StencilSource(String root, ResourcePatternResolver resolver) { this(root,resolver,null); }
    public static final String SETTINGS = "stencil-settings.yml";
    private static final String CLASSPATH = "classpath:";

    public StencilSource {
        if (durable == null && !root.startsWith(CLASSPATH) && !root.startsWith("file:"))
            throw new IllegalArgumentException("ローカルのステンシルのみ使用できます");
        Objects.requireNonNull(resolver);
        if (durable == null) {
            if (root.startsWith("file:")) Path.of(java.net.URI.create(root));
            else classpathName(root);
        }
        if (!root.endsWith("/")) root += "/";
    }

    private static String classpathName(String location) {
        int start = CLASSPATH.length();
        int end = location.length();
        while (start < end && location.charAt(start) == '/') start++;
        while (end > start && location.charAt(end - 1) == '/') end--;
        String name = location.substring(start, end);
        if (name.isBlank() || name.contains("\\") || name.contains(":") || name.contains("%")
                || name.contains("*") || name.contains("?"))
            throw new IllegalArgumentException("不正なクラスパスです");
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("不正なクラスパスです");
        }
        return name;
    }

    private Path localRoot() {
        return Path.of(java.net.URI.create(root));
    }

    public static String canonical(String id) {
        if (id == null || id.isBlank() || id.endsWith("/") || id.contains("//"))
            throw new IllegalArgumentException("ステンシルIDが不正です");
        return SanitizeUtil.sanitizeCanonicalPath(id.startsWith("/") ? id : "/" + id);
    }

    public static Path safeResolve(Path root, String name) {
        if (name.isBlank() || name.contains("\\") || name.startsWith("/") || name.matches("^[a-zA-Z]:.*"))
            throw new IllegalArgumentException("不正な相対パスです");
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path resolved = normalizedRoot.resolve(name).normalize();
        if (!resolved.startsWith(normalizedRoot) || resolved.equals(normalizedRoot))
            throw new IllegalArgumentException("不正な相対パスです");
        if (Files.isSymbolicLink(normalizedRoot)) throw new IllegalArgumentException("リンクは使用できません");
        Path path = normalizedRoot;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("不正な相対パスです");
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) throw new IllegalArgumentException("リンクは使用できません");
        }
        return resolved;
    }

    private static List<String> roots(String id, boolean localUser) {
        String name = canonical(id);
        List<String> roots = new ArrayList<>();
        for (String layer : new String[]{localUser ? StorageConfig.getUserStencilDir() : null, StorageConfig.getStandardStencilDir(),
                StorageConfig.getSamplesStencilDir()}) {
            if (layer == null || layer.isBlank()) continue;
            if (layer.startsWith("classpath:")) {
                int end = layer.length();
                while (end > CLASSPATH.length() && layer.charAt(end - 1) == '/') end--;
                String base = layer.substring(0, end);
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
        return versions(id,resolver,null);
    }
    public static List<String> versions(String id, ResourcePatternResolver resolver, DurableStencilLayer layer) throws IOException {
        Set<String> versions = new LinkedHashSet<>();
        if (layer != null) versions.addAll(layer.versions(canonical(id)));
        for (String base : roots(id,layer == null)) {
            Set<String> layerVersions = new TreeSet<>(Comparator.reverseOrder());
            if (base.startsWith("file:")) {
                Path directory = Path.of(java.net.URI.create(base));
                if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                try (var entries = Files.list(directory)) {
                    for (Path entry : entries.toList()) {
                        String serial = entry.getFileName().toString();
                        if (TemplateEngineProcessor.isSerialNoVal(serial)
                                && Files.isDirectory(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                && Files.isRegularFile(safeResolve(directory, serial + "/" + SETTINGS),
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS)) layerVersions.add(serial);
                    }
                }
            } else {
                String name = classpathName(base);
                if (!new ClassPathResource(name + "/", resolver.getClassLoader()).exists()) continue;
                for (Resource r : resolver.getResources(CLASSPATH + "/" + name + "/*/" + SETTINGS)) {
                    String[] parts = r.getURL().getPath().split("/");
                    String serial = parts[parts.length-2];
                    if (TemplateEngineProcessor.isSerialNoVal(serial)) layerVersions.add(serial);
                }
            }
            versions.addAll(layerVersions);
        }
        return List.copyOf(versions);
    }

    public static StencilSource resolve(String id, String serial, ResourcePatternResolver resolver) throws IOException {
        return resolve(id,serial,resolver,null);
    }
    public static StencilSource resolve(String id, String serial, ResourcePatternResolver resolver, DurableStencilLayer layer) throws IOException {
        if (!TemplateEngineProcessor.isSerialNoVal(serial)) throw new IllegalArgumentException("不正な版番号です");
        if (layer != null) {
            var stored = layer.find(canonical(id),serial);
            if (stored.isPresent()) return new StencilSource("database:" + canonical(id) + "/" + serial,resolver,stored.get());
        }
        for (String base : roots(id,layer == null)) {
            var source = new StencilSource(base + "/" + serial + "/", resolver);
            if (base.startsWith("file:")) safeResolve(Path.of(java.net.URI.create(base)), serial + "/" + SETTINGS);
            if (source.settings().exists()) return source;
        }
        throw new java.io.FileNotFoundException("ステンシル定義が見つかりません: " + id + "/" + serial);
    }

    private Resource storedResource(String name, String text) {
        if (text == null) throw new IllegalStateException("Stored revision lacks " + name);
        return new ByteArrayResource(text.getBytes(UTF_8),name) {
            @Override public String getFilename() { return name.substring(name.lastIndexOf('/')+1); }
            @Override public long lastModified() { return durable.createdAt().toEpochMilli(); }
        };
    }
    public Resource settings() {
        if (durable != null) return storedResource(SETTINGS,durable.files().get(SETTINGS));
        if (root.startsWith("file:"))
            return new FileSystemResource(safeResolve(localRoot(), SETTINGS));
        return new ClassPathResource(classpathName(root) + "/" + SETTINGS, resolver.getClassLoader());
    }

    public Map<String,Resource> files() throws IOException {
        Map<String,Resource> result = new TreeMap<>();
        if (durable != null) {
            durable.files().forEach((name,text) -> result.put(name,storedResource(name,text)));
            return result;
        }
        if (root.startsWith("file:")) {
            Path directory = localRoot();
            // Check the root and settings before walking. Files.walk does not follow links.
            settings();
            try (var entries = Files.walk(directory)) {
                for (Path entry : entries.toList()) {
                    if (entry.equals(directory)) continue;
                    if (Files.isSymbolicLink(entry)) throw new IOException("リンクは使用できません");
                    if (Files.isRegularFile(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        String relative = directory.relativize(entry).toString().replace(java.io.File.separatorChar, '/');
                        result.put(relative, new FileSystemResource(safeResolve(directory, relative)));
                    }
                }
            }
            return result;
        }
        String url = settings().getURL().toExternalForm();
        String prefix = url.substring(0, url.length() - SETTINGS.length());
        for (Resource r : resolver.getResources(CLASSPATH + "/" + classpathName(root) + "/**")) {
            if (!r.isReadable()) continue;
            String full = r.getURL().toExternalForm();
            if (!full.startsWith(prefix)) throw new IOException("版の外にあるファイルです");
            String relative = UriUtils.decode(full.substring(prefix.length()), UTF_8);
            if (result.putIfAbsent(relative, r) != null) throw new IOException("重複したファイル: " + relative);
        }
        return result;
    }
}
