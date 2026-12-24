package jp.vemi.ste;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import jp.vemi.ste.domain.engine.StencilSource;
import jp.vemi.ste.domain.engine.StencilLegacyTemplateSecurity;
import jp.vemi.ste.domain.engine.StencilTemplateSecurity;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.DictionaryMetaData;
import freemarker.cache.StringTemplateLoader;
import freemarker.template.TemplateException;
import java.io.StringWriter;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class StencilSecurityTest {
    @TempDir Path root;

    @Test void remoteLocatorsNeverBecomeResources() {
        var resolver = new PathMatchingResourcePatternResolver();
        for (String location : new String[]{"https://example.invalid/", "http://127.0.0.1/", "ftp://example.invalid/", "jar:https://example.invalid/a.jar!/"}) {
            assertThrows(IllegalArgumentException.class, () -> new StencilSource(location, resolver));
        }
    }

    @Test void localSettingsAndUnicodeFilesStayWithinRevision() throws Exception {
        Files.writeString(root.resolve(StencilSource.SETTINGS), "stencil: {}");
        Files.createDirectory(root.resolve("日本語"));
        Files.writeString(root.resolve("日本語/model.txt.ftl"), "model");
        var source = new StencilSource(root.toUri().toASCIIString(), new PathMatchingResourcePatternResolver());
        assertTrue(source.settings().exists());
        assertEquals(java.util.Set.of("stencil-settings.yml", "日本語/model.txt.ftl"), source.files().keySet());
    }

    @Test void rejectsTraversalAndSymlinkRootsAndFiles() throws Exception {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path revision = Files.createDirectory(root.resolve("revision"));
        Files.writeString(outside.resolve(StencilSource.SETTINGS), "stencil: {}");
        Path link = Files.createSymbolicLink(root.resolve("link"), outside);
        assertThrows(IllegalArgumentException.class, () -> StencilSource.safeResolve(revision, "../outside/" + StencilSource.SETTINGS));
        assertThrows(IllegalArgumentException.class, () -> StencilSource.safeResolve(link, StencilSource.SETTINGS));
        Files.createSymbolicLink(revision.resolve(StencilSource.SETTINGS), outside.resolve(StencilSource.SETTINGS));
        assertThrows(IllegalArgumentException.class, () -> new StencilSource(revision.toUri().toASCIIString(), new PathMatchingResourcePatternResolver()).settings());
    }

    @Test void safeYamlAcceptsTypedSettingsButRejectsTagsDuplicateKeysAndAliases() {
        var config = StencilSettingsReader.read("stencil: {config: {id: /sample, name: Example, serial: 261224A}}").getStencil().getConfig();
        assertEquals("/sample", config.getId());
        assertEquals("261224A", config.getSerial());
        assertThrows(RuntimeException.class, () -> StencilSettingsReader.read("!!java.lang.String not-a-settings-document"));
        assertThrows(RuntimeException.class, () -> StencilSettingsReader.read("stencil: {config: {name: !!java.lang.String tagged}}"));
        assertThrows(RuntimeException.class, () -> StencilSettingsReader.read("stencil: {config: {name: first, name: second}}"));
        assertThrows(RuntimeException.class, () -> StencilSettingsReader.read("stencil: &s {config: {name: sample}, dataElement: [*s]}"));
    }

    @Test void preservesLegacyLexicalStringsAndUntypedYamlValues() {
        var spec = StencilSettingsReader.read("stencil: {config: {lastUpdate: 2026-12-24}, "
                + "store: [{id: X, items: [{value: 0012, text: TRUE}]}], dataElement: [{v: 0012, x: Yes}]}").getStencil();
        assertEquals("2026-12-24", spec.getConfig().getLastUpdate());
        assertEquals("0012", spec.getStore().getFirst().getItems().getFirst().getValue());
        assertEquals("TRUE", spec.getStore().getFirst().getItems().getFirst().getText());
        assertEquals(10, spec.getDataElement().getFirst().get("v"));
        assertEquals(Boolean.TRUE, spec.getDataElement().getFirst().get("x"));
        assertEquals("0012", StencilSettingsReader.read("stencil: {config: {<<: {name: 0012}}}")
                .getStencil().getConfig().getName());
    }

    @Test void preservesScalarAliasValueRatherThanAnchorName() {
        var config = StencilSettingsReader.read("stencil: {config: {name: &alias 0012, description: *alias}}").getStencil().getConfig();
        assertEquals("0012", config.getName());
        assertEquals("0012", config.getDescription());
    }

    @Test void syntaxValidationUsesGrammarWithoutExecutingTheTemplate() throws Exception {
        StencilTemplateSecurity.validate("<#macro demo x>${x}</#macro><@demo x='ok'/>");
        StencilTemplateSecurity.validate("${'freemarker.template.utility.ObjectConstructor'?new()}");
        assertThrows(java.io.IOException.class, () -> StencilTemplateSecurity.validate("<#if true>"));
    }

    private String render(String template) throws Exception {
        var loader = new StringTemplateLoader();
        loader.putTemplate("test.ftl", template);
        var context = SteContext.standard("/test", "261224A");
        var output = new StringWriter();
        StencilLegacyTemplateSecurity.configuration(loader).getTemplate("test.ftl").process(
                Map.of("legacy", SteContext.StringContent.string("sampleName"),
                        "dictionary", new DictionaryMetaData(context),
                        "literal", "safe"), output);
        return output.toString();
    }

    @Test void permitsExplicitLegacyConversionsButDeniesJavaClassAndApiAccess() throws Exception {
        assertEquals("sampleName SampleName SampleName safe", render(
                "${legacy} ${legacy.ucc()} ${dictionary.toUcc('sampleName')} ${literal}"));
        assertThrows(TemplateException.class, () -> render("${'freemarker.template.utility.ObjectConstructor'?new()}"));
        assertThrows(TemplateException.class, () -> render("${literal?api}"));
        assertThrows(TemplateException.class, () -> render("${legacy.getClass()}"));
        assertThrows(TemplateException.class, () -> render("${dictionary.getClass()}"));
    }
}
