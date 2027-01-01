package jp.vemi.mirel.apps.mste.domain.service;

import jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository;
import jp.vemi.mirel.apps.mste.domain.dto.SuggestParameter;
import jp.vemi.mirel.apps.mste.domain.dto.SuggestResult;
import jp.vemi.mirel.foundation.web.api.dto.ApiRequest;
import jp.vemi.mirel.foundation.web.api.dto.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;


import java.util.Map;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = jp.vemi.mirel.MiplaApplication.class)
@ActiveProfiles("e2e")
@org.springframework.test.context.TestPropertySource(properties = "spring.main.allow-bean-definition-overriding=true")
@TestPropertySource(properties = {
        "spring.session.jdbc.initialize-schema=never",
        "spring.sql.init.mode=never"
})
public class SuggestServiceImpTest {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private org.springframework.mail.javamail.JavaMailSender javaMailSender;

    @Autowired
    SuggestServiceImp service;

    @MockitoBean
    MsteStencilRepository repository;

    @MockitoBean
    ResourcePatternResolver resolver; // engine内部呼び出しの null 回避

    @MockitoBean
    StencilEditorService catalog;

    @BeforeEach
    void setup() {
        Mockito.when(catalog.listStencils(null)).thenReturn(ApiResponse.<Map<String, Object>>builder()
                .data(Map.of("categories", List.of(Map.of("id", "/samples", "name", "Sample Stencils")),
                        "stencils", List.of(Map.of("id", "/samples/hello-world", "name", "Hello World Generator",
                                "categoryId", "/samples"))))
                .build());
    }

    private ApiResponse<SuggestResult> invoke(SuggestParameter p) {
        return service.invoke(ApiRequest.<SuggestParameter>builder().model(p).build());
    }

    @Test
    @DisplayName("初期ロード: selectFirstIfWildcard=false で全未選択")
    void initialLoad() {
        ApiResponse<SuggestResult> resp = invoke(SuggestParameter.builder()
                .stencilCategory("*")
                .stencilCd("*")
                .serialNo("*")
                .selectFirstIfWildcard(false)
                .build());
        SuggestResult model = extract(resp);
        assertNotNull(model.fltStrStencilCategory);
        assertTrue(model.fltStrStencilCategory.items.size() > 0, "Category list should not be empty");
        assertEquals("", model.fltStrStencilCategory.selected, "Category should not be auto-selected");
        // 早期 return: category未確定のためstencil以降は初期化されたまま（空リスト）
        assertNotNull(model.fltStrStencilCd, "Stencil field should be initialized");
        assertTrue(model.fltStrStencilCd.items.isEmpty(), "Stencil items should be empty when category not selected");
        assertNull(model.fltStrStencilCd.selected, "Stencil selected should be null");
    }

    @Test
    @DisplayName("カテゴリ auto-select → ステンシル/serial cascade")
    void categoryAutoSelect() {
        ApiResponse<SuggestResult> resp = invoke(SuggestParameter.builder()
                .stencilCategory("*")
                .stencilCd("*")
                .serialNo("*")
                .selectFirstIfWildcard(true)
                .build());
        SuggestResult model = extract(resp);
        assertNotNull(model.fltStrStencilCategory);
        assertEquals("/samples", model.fltStrStencilCategory.selected);
        // stencil list 取得済み
        assertNotNull(model.fltStrStencilCd);
        assertEquals("/samples/hello-world", model.fltStrStencilCd.selected);
        // serial は auto select され engine が呼ばれている想定 (serial list が空なら selected 空)
        assertNotNull(model.fltStrSerialNo);
    }

    @Nested
    class SerialPhase {
        @Test
        @DisplayName("serial=* かつ selectFirstIfWildcard=false で params 未取得")
        void serialPending() {
            ApiResponse<SuggestResult> resp = invoke(SuggestParameter.builder()
                    .stencilCategory("/samples")
                    .stencilCd("/samples/hello-world")
                    .serialNo("*")
                    .selectFirstIfWildcard(false)
                    .build());
            SuggestResult model = extract(resp);
            assertNotNull(model.fltStrSerialNo);
            assertEquals("", model.fltStrSerialNo.selected);
            // serial 未確定なので params/stencil は null/未設定
            assertTrue(model.params == null || model.params.childs == null || model.params.childs.isEmpty());
        }
    }

    private SuggestResult extract(ApiResponse<SuggestResult> resp) {
        // ModelWrapper(data.model) の取り出し (unsafe cast 前提)
        Object data = resp.getData();
        try {
            return (SuggestResult) org.springframework.test.util.ReflectionTestUtils.getField(data, "model");
        } catch (Exception e) {
            fail("ModelWrapper unwrap failed: " + e.getMessage());
            return null;
        }
    }
}
