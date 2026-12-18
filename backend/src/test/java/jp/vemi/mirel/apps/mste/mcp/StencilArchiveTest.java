package jp.vemi.mirel.apps.mste.mcp;

import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.foundation.mcp.McpGateway.Rejected;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.engine.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mockStatic;

class StencilArchiveTest {
    @TempDir Path root;

    @Test void matchesWebEngineAndWorkspaceDigest() throws Exception {
        try (var storage = mockStatic(StorageConfig.class)) {
            storage.when(StorageConfig::getStorageDir).thenReturn(root.toString());
            storage.when(StorageConfig::getUserStencilDir).thenReturn(root.resolve("user").toString());
            storage.when(StorageConfig::getStandardStencilDir).thenReturn(root.resolve("standard").toString());
            storage.when(StorageConfig::getSamplesStencilDir).thenReturn("classpath:/promarker/stencil/samples");
            var resolver = new PathMatchingResourcePatternResolver();
            String id = "/samples/python-boundary";
            var source = StencilSource.resolve(id, "261218A", resolver);
            var values = new HashMap<String,Object>();
            values.put("stencilCanonicalName", id);
            values.put("serialNo", "261218A");
            values.put("forbidden", "sqlite3");
            var engine = TemplateEngineProcessor.create(SteContext.newSteContext(values), resolver);
            var dir = Path.of(engine.execute());
            var expected = new TreeMap<String,String>();
            try (var paths = Files.walk(dir)) {
                for (var file : paths.filter(Files::isRegularFile).toList())
                    expected.put(dir.relativize(file).toString(), StencilArchive.hash(Files.readAllBytes(file)));
            }
            var result = StencilArchive.render(source,
                "db996e7aabdfd0efb1a535a6dddce7411fa2bb252f74639bb32cef43c496d266",
                StencilArchive.hash(source.settings().getContentAsByteArray()), Map.of("forbidden", "sqlite3"));
            var actual = new TreeMap<String,String>();
            var raw = Base64.getDecoder().decode((String)result.get("archiveBase64"));
            try (var zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry())
                    actual.put(entry.getName().substring("generated/".length()), StencilArchive.hash(zip.readAllBytes()));
            }
            assertEquals(4, actual.size());
            assertEquals(expected, actual);
        }
    }

    @Test void rejectUnsafePathsAndOversizedOutput() throws Exception {
        var source = new StencilSource(root.toUri().toString(), new PathMatchingResourcePatternResolver());
        var files = new TreeMap<String,byte[]>();
        files.put(StencilSource.SETTINGS, "settings".getBytes());
        files.put("_name_.ftl", "${text}".getBytes());
        for (var entry : files.entrySet()) Files.write(root.resolve(entry.getKey()), entry.getValue());
        String hash = StencilArchive.fingerprint(files);
        String settings = StencilArchive.hash(files.get(StencilSource.SETTINGS));
        for (String name : List.of("../outside", ".git", ".promarker", "..", "unsafe/path"))
            assertThrows(Rejected.class, () -> StencilArchive.render(source, hash, settings, Map.of("name",name,"text","x")));
        assertThrows(Exception.class, () -> StencilArchive.render(source, hash, settings,
            Map.of("name","safe","text","x".repeat(1048577))));
    }
}
