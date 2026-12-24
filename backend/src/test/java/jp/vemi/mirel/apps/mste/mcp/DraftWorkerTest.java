package jp.vemi.mirel.apps.mste.mcp;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DraftWorkerTest {
    private static final String SETTINGS = """
        stencil:
          config: {id: /example, serial: 261219A}
          dataElement: [{id: name}]
          dataDomain:
            - id: name
              type: text
              validation: {required: true, pattern: '^[a-z]+$'}
        """;

    private byte[] request(String settings, String path, String tpl, String value) throws Exception {
        var files = new TreeMap<String,byte[]>();
        files.put("stencil-settings.yml", settings.getBytes(StandardCharsets.UTF_8));
        files.put(path, tpl.getBytes(StandardCharsets.UTF_8));
        return new ObjectMapper().writeValueAsBytes(Map.of("files", files, "inputs", Map.of("name", value),
            "stencilSha256", StencilArchive.fingerprint(files)));
    }

    @Test void isolatedSnapshotUsesPublishedRenderer() throws Exception {
        var result = DraftWorker.run(request(SETTINGS, "files/_name_.txt.ftl", "Hi ${name}", "test"));
        assertEquals("draft", result.get("mode"));
        assertEquals(List.of(Map.of("path","test.txt","sha256",StencilArchive.hash("Hi test".getBytes()))),
            result.get("files"));
        assertFalse(result.containsKey("archiveBase64"));
        assertEquals(Map.of("test.txt", "Hi test"), result.get("outputs"));
    }

    @Test void rejectsInvalidOrUnsupportedInputsAndPaths() throws Exception {
        for (String name : List.of("files/../outside.ftl","files/.env.ftl","app/main.ftl","files/test.txt","files/a\\b.ftl"))
            assertThrows(Exception.class, () -> DraftWorker.run(request(SETTINGS, name,"Hi","test")));
        for (String type : List.of("file","password","unknown"))
            assertThrows(Exception.class, () -> DraftWorker.run(request(SETTINGS.replace("type: text","type: "+type),
                "files/t.ftl","Hi","test")));
        assertThrows(Exception.class, () -> DraftWorker.run(request(SETTINGS,"files/a.ftl","Hi","123")));
        assertThrows(Exception.class, () -> DraftWorker.run(request(SETTINGS,"files/a.ftl","${missing}","test")));
        var raw = request(SETTINGS,"files/a.ftl","Hi","test");
        var tampered = new String(raw, StandardCharsets.UTF_8).replace("files/a","files/b");
        assertThrows(Exception.class, () -> DraftWorker.run(tampered.getBytes(StandardCharsets.UTF_8)));
    }
}
