import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.engine.StencilInputs;
import jp.vemi.ste.domain.engine.TemplateEngineProcessor;
import java.nio.file.*;
import java.util.*;
import static org.mockito.Mockito.mockStatic;

// Invoke the product processor with isolated storage, without registering a stencil.
public class Render {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var jobs = json.readValue(Path.of(args[0]).toFile(),
                new TypeReference<List<Map<String,Object>>>() {});
        var root = Path.of(args[1]).toRealPath();
        try (var storage = mockStatic(StorageConfig.class)) {
            storage.when(StorageConfig::getStorageDir).thenReturn(root.resolve("storage").toString());
            storage.when(StorageConfig::getUserStencilDir).thenReturn(root.resolve("user").toString());
            storage.when(StorageConfig::getStandardStencilDir).thenReturn(root.resolve("standard").toString());
            storage.when(StorageConfig::getSamplesStencilDir).thenReturn("classpath:/promarker/stencil/samples");
            for (var job : jobs) {
                String path = (String) job.remove("target");
                var values = new HashMap<>(job);
                var engine = TemplateEngineProcessor.create(SteContext.newSteContext(job), null);
                var errors = StencilInputs.validate(engine.getStencilSettings(), values);
                if (!errors.isEmpty()) throw new IllegalArgumentException(errors.toString());
                Path output = Path.of(engine.execute()).toRealPath();
                if (!output.startsWith(root)) throw new IllegalStateException("Output escaped scratch");
                try (var files = Files.walk(output)) {
                    var actual = files.filter(Files::isRegularFile).toList();
                    Path expected = output.resolve(path).normalize();
                    if (!expected.startsWith(output) || !actual.equals(List.of(expected)))
                        throw new IllegalStateException("Expected " + path + ", got " + actual);
                    System.out.println("RESULT " + expected);
                }
            }
        }
    }
}
