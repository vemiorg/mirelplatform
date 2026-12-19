package jp.vemi.mirel.apps.mste.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import freemarker.cache.StringTemplateLoader;
import freemarker.core.TemplateClassResolver;
import freemarker.template.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.engine.StencilSource;

/** Render only the bytes approved by the publisher. No mutable output directory or download URL. */
final class StencilArchive {
    private static final int LIMIT = 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    static String hash(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    // Match workspace.py source_digest (sorted UTF-8 JSON with Python's default separators).
    static String fingerprint(SortedMap<String,byte[]> files) throws Exception {
        var manifest = new StringJoiner(", ", "{", "}");
        for (var entry : files.entrySet())
            manifest.add(JSON.writeValueAsString(entry.getKey()) + ": \"" + hash(entry.getValue()) + "\"");
        return hash(manifest.toString().getBytes(StandardCharsets.UTF_8));
    }

    static SortedMap<String,byte[]> snapshot(StencilSource source, String settingsHash) throws Exception {
        var files = new TreeMap<String,byte[]>();
        int remaining = LIMIT;
        for (var entry : source.files().entrySet()) {
            if (files.size() >= 128) throw Rejected.unavailable();
            try (var input = entry.getValue().getInputStream()) {
                var bytes = input.readNBytes(remaining + 1);
                remaining -= bytes.length;
                if (remaining < 0) throw Rejected.unavailable();
                files.put(entry.getKey(), bytes);
            }
        }
        if (!files.containsKey(StencilSource.SETTINGS) || !settingsHash.equals(hash(files.get(StencilSource.SETTINGS))))
            throw Rejected.unavailable();
        return files;
    }

    static Map<String,Object> render(StencilSource source, String expected, String settingsHash,
                                      Map<String,Object> model) throws Exception {
        return render(source, expected, settingsHash, model, true);
    }

    static Map<String,Object> render(StencilSource source, String expected, String settingsHash,
                                      Map<String,Object> model, boolean includeArchive) throws Exception {
        return render(snapshot(source, settingsHash), expected, model, includeArchive);
    }

    static Map<String,Object> render(SortedMap<String,byte[]> files, String expected,
                                     Map<String,Object> model, boolean includeArchive) throws Exception {
        if (!expected.equals(fingerprint(files))) throw Rejected.unavailable();
        var result = new ByteArrayOutputStream();
        var manifest = new ArrayList<Map<String,String>>();
        try (var zip = includeArchive ? new ZipOutputStream(result) : null) {
            for (var output : renderText(files, model).entrySet()) {
                var path = output.getKey();
                var bytes = output.getValue().getBytes(StandardCharsets.UTF_8);
                if (zip != null) {
                    var file = new ZipEntry("generated/" + path);
                    file.setTimeLocal(java.time.LocalDateTime.of(2000,1,1,0,0));
                    zip.putNextEntry(file);
                    zip.write(bytes);
                    zip.closeEntry();
                }
                manifest.add(Map.of("path", path, "sha256", hash(bytes)));
            }
        }
        if (!includeArchive) return Map.of("stencilSha256", expected, "files", manifest);
        byte[] raw = result.toByteArray();
        return Map.of("stencilSha256", expected, "archiveSha256", hash(raw),
            "archiveBase64", Base64.getEncoder().encodeToString(raw), "files", manifest);
    }

    // Called only after publication checks, or in a disposable authoring worker.
    static Map<String,String> renderText(SortedMap<String,byte[]> files, Map<String,Object> model) throws Exception {
        var loader = new StringTemplateLoader();
        var names = new TreeSet<String>();
        boolean nested = files.keySet().stream().anyMatch(n -> n.startsWith("files/"));
        for (var entry : files.entrySet()) {
            String name = entry.getKey();
            if (name.equals(StencilSource.SETTINGS) || name.endsWith(".gitkeep") || nested && !name.startsWith("files/")) continue;
            if (nested) name = name.substring(6);
            loader.putTemplate(name, StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(entry.getValue())).toString());
            names.add(name);
        }
        if (names.isEmpty()) throw Rejected.unavailable();
        var cfg = new Configuration(Configuration.VERSION_2_3_29);
        cfg.setTemplateLoader(loader);
        cfg.setLocalizedLookup(false);
        cfg.setLogTemplateExceptions(false);
        cfg.setTemplateExceptionHandler(TemplateExceptionHandler.RETHROW_HANDLER);
        cfg.setNewBuiltinClassResolver(TemplateClassResolver.ALLOWS_NOTHING_RESOLVER);
        cfg.setAPIBuiltinEnabled(false);
        cfg.setObjectWrapper(new SimpleObjectWrapper(Configuration.VERSION_2_3_29));
        var paths = new HashSet<String>();
        int budget = LIMIT;
        var outputs = new LinkedHashMap<String,String>();
        for (var name : names) {
            String path = name;
            for (var value : model.entrySet()) {
                String marker = "_" + value.getKey() + "_";
                if (!path.contains(marker)) continue;
                if (!(value.getValue() instanceof String || value.getValue() instanceof Number
                        || value.getValue() instanceof Boolean)) throw Rejected.unavailable();
                String part = value.getValue().toString();
                if (part.contains("/") || part.contains("\\")) throw Rejected.unavailable();
                path = path.replace(marker, part);
            }
            if (path.endsWith(".ftl")) path = path.substring(0, path.length()-4);
            checkPath(path, paths);
            var writer = new LimitedWriter(budget);
            cfg.getTemplate(name, "UTF-8").process(model, writer);
            var bytes = writer.text.toString().getBytes(StandardCharsets.UTF_8);
            budget -= bytes.length;
            if (budget < 0) throw Rejected.unavailable();
            outputs.put(path, writer.text.toString());
        }
        return outputs;
    }

    static void checkPath(String path, Set<String> paths) {
        String normalized = java.text.Normalizer.normalize(path, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        String[] parts = normalized.split("/", -1);
        if (path.length() > 1024 || parts.length > 64 || !paths.add(normalized)) throw Rejected.unavailable();
        for (String part : parts)
            if (part.isBlank() || part.endsWith(".") || part.endsWith(" ") || part.contains("\\") || part.contains(":")
                    || part.chars().anyMatch(Character::isISOControl) || Set.of(".git", ".promarker").contains(part))
                throw Rejected.unavailable();
    }

    private static final class LimitedWriter extends Writer {
        private final StringBuilder text = new StringBuilder();
        private final int limit;
        LimitedWriter(int limit) { this.limit = limit; }
        @Override public void write(char[] data, int start, int length) {
            if (length > limit - text.length()) throw Rejected.unavailable();
            text.append(data, start, length);
        }
        @Override public void flush() {}
        @Override public void close() {}
    }
}
