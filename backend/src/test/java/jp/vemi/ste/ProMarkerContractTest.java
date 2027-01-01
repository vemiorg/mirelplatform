package jp.vemi.ste;

import java.nio.file.*;
import java.util.*;
import jp.vemi.mirel.apps.mste.domain.service.StencilEditorService;
import jp.vemi.mirel.foundation.web.api.dto.ApiRequest;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.util.ReflectionTestUtils;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.application.controller.StencilEditorController;
import jp.vemi.mirel.apps.mste.domain.dto.SaveStencilParameter;
import jp.vemi.mirel.apps.mste.domain.service.GenerateServiceImp;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.engine.TemplateEngineProcessor;
import static org.junit.jupiter.api.Assertions.*;

class ProMarkerContractTest {
    @TempDir Path root;
    private org.mockito.MockedStatic<StorageConfig> storage;

    @BeforeEach void storage() throws Exception {
        storage = mockStatic(StorageConfig.class);
        storage.when(StorageConfig::getStorageDir).thenReturn(root.resolve("storage").toString());
        storage.when(StorageConfig::getUserStencilDir).thenReturn(root.resolve("user").toString());
        storage.when(StorageConfig::getStandardStencilDir).thenReturn(root.resolve("standard").toString());
        storage.when(StorageConfig::getSamplesStencilDir).thenReturn("classpath:/promarker/stencil/samples");
        var fixtures = Path.of(getClass().getResource("/contract-workspace").toURI());
        org.springframework.util.FileSystemUtils.copyRecursively(fixtures, root.resolve("standard/workspace"));
    }
    @AfterEach void resetStorage() { storage.close(); }

    @Test void explicitVersionCannotFallBack() {
        var values = hello("Alice","ja");
        values.put("serialNo","990101Z");
        assertThrows(jp.vemi.framework.exeption.MirelSystemException.class, () -> generate(values));
    }

    @Test void upperLayerAndParent() throws Exception {
        Path path = root.resolve("user/workspace/python/261218A");
        Files.createDirectories(path.resolve("files"));
        Files.writeString(path.resolve("stencil-settings.yml"),
            "stencil: {config: {id: /workspace/python, name: Child}, dataElement: [{id: flag}]}");
        Files.writeString(path.getParent().getParent().resolve("common_stencil-settings.yml"),
            "stencil: {dataDomain: [{id: flag, type: text, value: inherited}]}");
        Files.writeString(path.resolve("files/name.ftl"), "${flag}");
        assertEquals(Map.of("name","inherited"), generate(Map.of(
            "stencilCanonicalName", "/workspace/python","serialNo","261218A")));
    }

    @Test void rejectsSymlinkToParentCommonSettingsOutsideLayer() throws Exception {
        Path path = root.resolve("user/workspace/python/261218A");
        Files.createDirectories(path.resolve("files"));
        Files.writeString(path.resolve("stencil-settings.yml"),
                "stencil: {config: {id: /workspace/python, name: Child}, dataElement: [{id: flag}]}");
        Files.writeString(path.resolve("files/name.ftl"), "${flag}");
        Path outside = root.resolve("outside.yml");
        Files.writeString(outside, "stencil: {dataDomain: [{id: flag, type: text, value: outside}]}");
        Files.createSymbolicLink(path.getParent().getParent().resolve("common_stencil-settings.yml"), outside);
        assertThrows(IllegalArgumentException.class, () -> generate(Map.of(
                "stencilCanonicalName", "/workspace/python", "serialNo", "261218A")));
    }

    @Test void duplicateOutputsAndEmptyRevisionFail() throws Exception {
        Path path = root.resolve("standard/workspace/pair/261218A/files");
        var values = Map.<String,Object>of("stencilCanonicalName","/workspace/pair","serialNo","261218A");
        org.springframework.util.FileSystemUtils.deleteRecursively(path);
        Files.createDirectories(path);
        assertThrows(jp.vemi.framework.exeption.MirelApplicationException.class, () -> generate(values));
        Files.writeString(path.resolve("same.ftl"), "a");
        Files.writeString(path.resolve("same"), "b");
        assertThrows(jp.vemi.framework.exeption.MirelSystemException.class, () -> generate(values));
    }

    @Test void invalidPackageAndBlankName() {
        var service = new GenerateServiceImp();
        assertFalse(service.validate(Map.of("stencilCanonicalName","/samples/springboot/spring-boot-service",
            "serialNo","250101A","packageGroup","bad-name")).isEmpty());
        assertFalse(service.validate(hello("","ja")).isEmpty());
        assertTrue(service.validate(Map.of("stencilCanonicalName","/samples/hello-world","serialNo","250913A")).isEmpty());
    }

    Map<String,Object> hello(String name,String lang) {
        return new HashMap<>(Map.of("stencilCanonicalName","/samples/hello-world",
            "serialNo","250913A","userName",name,"language",lang,"message","hello"));
    }
    Map<String,String> generate(Map<String,Object> values) throws Exception {
        var engine = TemplateEngineProcessor.create(SteContext.newSteContext(values),
            new PathMatchingResourcePatternResolver());
        Path dir = Path.of(engine.execute()).toAbsolutePath().normalize();
        assertTrue(dir.startsWith(root));
        Map<String,String> result = new TreeMap<>();
        try (var files = Files.walk(dir)) {
            for (Path f : files.filter(Files::isRegularFile).toList())
                result.put(dir.relativize(f).toString(), Files.readString(f));
        }
        return result;
    }
    void greeting(String lang,String prefix) throws Exception {
        var out = generate(hello("Alice",lang));
        assertEquals(1,out.size(),out.keySet().toString());
        assertTrue(out.values().iterator().next().contains(prefix+" Alice"));
    }
    @Test void catalogSampleCanBeSelectedWhenRestoredDatabaseStencilMasterIsEmpty() throws Exception {
        var catalog = new jp.vemi.mirel.apps.mste.domain.service.StencilEditorServiceImp();
        ReflectionTestUtils.setField(catalog, "storageService", mock(jp.vemi.framework.storage.StorageService.class));
        var list = catalog.listStencils(null);
        assertTrue(list.getErrors() == null || list.getErrors().isEmpty());
        @SuppressWarnings("unchecked")
        var stencils = (List<Map<String,Object>>) list.getData().get("stencils");
        var hello = stencils.stream().filter(s -> "/samples/hello-world".equals(s.get("id"))).findFirst().orElseThrow();
        assertEquals("250913A", hello.get("latestSerial"));
        var suggest = new jp.vemi.mirel.apps.mste.domain.service.SuggestServiceImp();
        ReflectionTestUtils.setField(suggest, "stencilCatalog", catalog);
        ReflectionTestUtils.setField(suggest, "resourcePatternResolver", new PathMatchingResourcePatternResolver());
        var input = jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter.builder()
            .stencilCategory((String)hello.get("categoryId")).stencilCd((String)hello.get("id"))
            .serialNo((String)hello.get("latestSerial")).selectFirstIfWildcard(false).build();
        var response = suggest.invoke(ApiRequest.<jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter>builder().model(input).build());
        assertTrue(response.getErrors() == null || response.getErrors().isEmpty(), String.valueOf(response.getErrors()));
        Object data = response.getData();
        var model = (jp.vemi.mirel.apps.mste.domain.dto.SuggestResult)ReflectionTestUtils.getField(data, "model");
        assertEquals(hello.get("id"), model.fltStrStencilCd.selected);
        assertEquals(hello.get("latestSerial"), model.fltStrSerialNo.selected);
        assertNotNull(model.stencil);
        assertFalse(model.params.childs.isEmpty());

        // Other deployed samples must use their own catalog category and exact revision.
        for (var expected : Map.of("/samples/python-boundary", "261218A",
                "/samples/springboot/spring-boot-service", "250101A").entrySet()) {
            var sample = stencils.stream().filter(s -> expected.getKey().equals(s.get("id"))).findFirst().orElseThrow();
            assertEquals(expected.getValue(), sample.get("latestSerial"));
            var moreInput = jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter.builder()
                .stencilCategory((String)sample.get("categoryId")).stencilCd(expected.getKey())
                .serialNo(expected.getValue()).selectFirstIfWildcard(false).build();
            var more = suggest.invoke(ApiRequest.<jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter>builder().model(moreInput).build());
            assertTrue(more.getErrors() == null || more.getErrors().isEmpty(), String.valueOf(more.getErrors()));
            var moreModel = (jp.vemi.mirel.apps.mste.domain.dto.SuggestResult)ReflectionTestUtils.getField(more.getData(), "model");
            assertEquals(expected.getKey(), moreModel.fltStrStencilCd.selected);
            assertEquals(expected.getValue(), moreModel.fltStrSerialNo.selected);
            assertNotNull(moreModel.stencil);
        }
        var badInput = jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter.builder()
            .stencilCategory((String)hello.get("categoryId")).stencilCd((String)hello.get("id"))
            .serialNo("990101Z").selectFirstIfWildcard(false).build();
        var bad = suggest.invoke(ApiRequest.<jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter>builder().model(badInput).build());
        assertFalse(bad.getErrors().isEmpty(), "An unavailable explicit revision must never silently fall back");
    }
    @Test void japanese() throws Exception { greeting("ja","こんにちは"); }
    @Test void english() throws Exception { greeting("en","Hello"); }
    @Test void requiredIdentity() {
        assertEquals(2,new GenerateServiceImp().validate(Map.of()).size());
    }
    @Test void validIdentity() {
        assertTrue(new GenerateServiceImp().validate(hello("Alice","en")).isEmpty());
    }
    @Test void rejectUnknownLanguageAtValidation() {
        assertFalse(new GenerateServiceImp().validate(hello("Alice","fr")).isEmpty());
    }
    @Test void rejectShortNameAtValidation() {
        assertFalse(new GenerateServiceImp().validate(hello("A","ja")).isEmpty());
    }
    @Test void rejectInvalidNameAtValidation() {
        assertFalse(new GenerateServiceImp().validate(hello("A B","ja")).isEmpty());
    }
    @SuppressWarnings("unchecked")
    SaveStencilParameter saveParams() {
        var controller = new StencilEditorController();
        var service = mock(StencilEditorService.class);
        ReflectionTestUtils.setField(controller,"stencilEditorService",service);
        controller.saveStencil(Map.of("content",
            Map.of("stencilId","/samples/hello-world","serial","250913A","message","probe",
                "config",Map.of("serial","250913A"),"files",List.of(
                    Map.of("path","files/hello.ftl","content","")))));
        var captured = org.mockito.ArgumentCaptor.forClass(ApiRequest.class);
        verify(service).saveStencil(captured.capture());
        return (SaveStencilParameter) captured.getValue().getModel();
    }
    @Test void preserveConfig() { assertNotNull(saveParams().getConfig()); }
    @Test void preserveEmptyEdit() {
        var files = saveParams().getFiles();
        assertNotNull(files);
        assertEquals(1,files.size());
        assertEquals("",files.get(0).getContent());
    }
    @Test void preserveIdentity() {
        var p = saveParams();
        assertEquals("/samples/hello-world",p.getStencilId());
        assertEquals("250913A",p.getSerial());
    }
    @Test void invalidLanguageInEngine() throws Exception {
        var vals = hello("Alice","fr");
        var engine = TemplateEngineProcessor.create(SteContext.newSteContext(vals),
            new PathMatchingResourcePatternResolver());
        assertThrows(jp.vemi.framework.exeption.MirelApplicationException.class,() -> engine.execute());
    }
    @Test void bundledBoundaryIncludesTrustedPolicyAndParameterizedRule() throws Exception {
        var output = generate(Map.of("stencilCanonicalName", "/samples/python-boundary",
            "serialNo", "261218A", "forbidden", "requests"));
        assertEquals(Set.of("AGENTS.md", ".agents/skills/check-boundary/SKILL.md",
            ".github/workflows/boundary.yml", "tools/check_boundary.py"), output.keySet());
        assertTrue(output.values().stream().allMatch(text -> text.contains("requests")));
        String workflow = output.get(".github/workflows/boundary.yml");
        assertTrue(workflow.contains("${{ github.event.pull_request.base.sha }}"));
        assertTrue(workflow.contains("policy/tools/check_boundary.py"));
    }

    @Test void bundledBoundaryRejectsInvalidModule() {
        assertThrows(jp.vemi.framework.exeption.MirelApplicationException.class, () ->
            generate(Map.of("stencilCanonicalName", "/samples/python-boundary",
                "serialNo", "261218A", "forbidden", "a-b")));
    }

    @Test void workspacePaths() throws Exception { workspace("/workspace/python"); }
    @Test void workspaceNoSlash() throws Exception { workspace("workspace/python"); }
    @Test void sameBasename() throws Exception {
        var out = generate(Map.of("stencilCanonicalName","/workspace/pair",
            "serialNo","261218A","forbidden","sqlite3"));
        assertEquals(Map.of("日本語/model.txt","left","other/model.txt","right"),out);
    }
    void workspace(String id) throws Exception {
        var out = generate(Map.of("stencilCanonicalName",id,
            "serialNo","261218A","forbidden","sqlite3"));
        assertEquals(Set.of("AGENTS.md",".agents/skills/check-boundary/SKILL.md",
            ".github/workflows/boundary.yml","tools/check_boundary.py"),out.keySet());
        assertTrue(out.values().stream().allMatch(v -> v.contains("sqlite3")));
    }
    @Test void springYamlId() throws Exception { springPaths("/samples/springboot/spring-boot-service"); }
    @Test void springPhysicalId() throws Exception { springPaths("/springboot/spring-boot-service"); }
    void springPaths(String id) throws Exception {
        var input = new HashMap<String,Object>(Map.of("stencilCanonicalName",id,
            "serialNo","250101A","packageGroup","com.example","applicationId","sampleApp",
            "serviceId","userService","serviceName","ユーザーサービス","eventId","get","eventName","取得",
            "version","1.0","author","mirelplatform"));
        input.put("vendor","Open Source Community");
        var out = generate(input);
        assertEquals(8,out.size(),out.keySet().toString());
        assertTrue(out.keySet().stream().allMatch(p -> p.startsWith("src/main/") && p.contains("/com/example/sampleApp/")));
        assertTrue(out.values().stream().noneMatch(String::isBlank));
    }
    @Test void failedCommitRetractsRevisionAndPreservesPrevious() throws Exception {
        var repo = mock(jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository.class);
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        var tx = new org.springframework.transaction.support.TransactionTemplate(manager);
        var store = new jp.vemi.mirel.apps.mste.domain.service.StencilRevisionStore(repo, tx);
        var param = new SaveStencilParameter();
        param.setStencilId("/test/example");
        param.setConfig(new jp.vemi.mirel.apps.mste.domain.dto.StencilConfigDto());
        var yaml = new jp.vemi.mirel.apps.mste.domain.dto.StencilFileDto();
        yaml.setPath("stencil-settings.yml");
        yaml.setContent("# 🧪 keep\nstencil: {config: {id: /test/example, name: Test, serial: 250913A}}");
        var template = new jp.vemi.mirel.apps.mste.domain.dto.StencilFileDto();
        template.setPath("files/example.ftl");
        template.setContent("first");
        param.setFiles(List.of(yaml, template));
        String first = store.save(param);
        Path dir = root.resolve("user/test/example");
        String saved = Files.readString(dir.resolve(first + "/stencil-settings.yml"));
        assertEquals(yaml.getContent().replace("250913A",first), saved);
        template.setContent("second");
        doThrow(new IllegalStateException("commit failure")).when(manager).commit(any());
        assertThrows(IllegalStateException.class, () -> store.save(param));
        assertEquals("first",Files.readString(dir.resolve(first + "/files/example.ftl")));
        try (var entries = Files.list(dir)) { assertEquals(1,entries.count()); }
    }

    @Test void catalogExposesTagsUseCaseAndIconForDiscovery() throws Exception {
        var service = new jp.vemi.mirel.apps.mste.domain.service.StencilEditorServiceImp();
        ReflectionTestUtils.setField(service, "storageService", mock(jp.vemi.framework.storage.StorageService.class));
        var folder = Files.createDirectories(root.resolve("user/apps/leaf/261218A"));
        Files.writeString(folder.resolve("stencil-settings.yml"),
                "stencil: {config: {id: /apps/leaf, name: Leaf, categoryId: /apps, "
                + "icon: leaf, tags: [Java, Spring Boot], useCase: アプリ開発/バックエンド/サービス層}}");
        var result = service.listStencils("/apps").getData();
        var catalog = (List<?>) result.get("stencils");
        var item = (Map<?, ?>) catalog.get(0);
        assertEquals("アプリ開発/バックエンド/サービス層", item.get("useCase"));
        assertEquals("leaf", item.get("icon"));
        assertEquals(List.of("Java","Spring Boot"), item.get("tags"));
    }

    @Test void catalogAdvertisesOnlyConfiguredMcpResourceAndScopes() {
        var controller = new StencilEditorController();
        var service = mock(StencilEditorService.class);
        ReflectionTestUtils.setField(controller, "stencilEditorService", service);
        var response = new jp.vemi.mirel.foundation.web.api.dto.ApiResponse<Map<String,Object>>();
        response.setData(Map.of("stencils", List.of()));
        when(service.listStencils(null)).thenReturn(response);
        assertEquals(Map.of("enabled", false), controller.listStencils(null).getBody().getData().get("mcp"));
        var resource = "https://example.org/mipla2/mcp";
        ReflectionTestUtils.setField(controller, "mcp", new jp.vemi.mirel.foundation.mcp.McpResourceMetadata(
                resource, "https://example.org/mipla2"));
        assertEquals(Map.of("enabled",true,"resource",resource,"scopes", List.of("promarker:read")),
                controller.listStencils(null).getBody().getData().get("mcp"));
    }

    @Test void createOnlyRejectsAnExistingIdWithoutPublishingAnotherRevision() throws Exception {
        var repo = mock(jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository.class);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                mock(org.springframework.transaction.PlatformTransactionManager.class));
        var store = new jp.vemi.mirel.apps.mste.domain.service.StencilRevisionStore(repo, tx);
        var request = saveParams();
        request.setCreateOnly(true);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> store.save(request)).getMessage().contains("既に存在"));
        verifyNoInteractions(repo);
    }
}
