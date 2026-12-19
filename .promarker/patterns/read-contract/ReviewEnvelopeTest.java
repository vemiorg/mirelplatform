import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import jp.vemi.mirel.apps.announcement.controller.AnnouncementController;
import jp.vemi.mirel.apps.announcement.domain.service.AnnouncementService;
import jp.vemi.mirel.foundation.abst.dao.entity.User;
import jp.vemi.mirel.foundation.context.ExecutionContext;
import jp.vemi.mirel.apps.studio.application.controller.ModelController;
import jp.vemi.mirel.apps.studio.domain.service.ModelService;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModel;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModelHeader;

class ReviewEnvelopeTest {
    private static final String NOTICE = "/api/announcements/unread-count";
    private final ExecutionContext ctx = mock(ExecutionContext.class);
    private final AnnouncementService service = mock(AnnouncementService.class);

    @Test void anonymous() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new AnnouncementController(service, ctx)).build();
        mvc.perform(get(NOTICE).accept("application/json")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @ParameterizedTest(name = "unread({0})") @ValueSource(ints = {0, 1, 99, 100})
    void unread(int count) throws Exception {
        var user = mock(User.class);
        when(ctx.isAuthenticated()).thenReturn(true);
        when(ctx.getCurrentUser()).thenReturn(user);
        when(ctx.getCurrentTenantId()).thenReturn("t1");
        when(user.getUserId()).thenReturn("u1");
        when(user.getRoles()).thenReturn("reader,editor");
        var roles = List.of("reader","editor");
        when(service.getUnreadCount("u1","t1",roles)).thenReturn((long)count);
        var mvc = MockMvcBuilders.standaloneSetup(new AnnouncementController(service, ctx)).build();
        var result = mvc.perform(get(NOTICE).accept("application/json")).andExpect(status().isOk())
            .andExpect(jsonPath("$.count").isNumber()).andExpect(jsonPath("$.count").value(count))
            .andReturn();
        verify(service).getUnreadCount("u1","t1",roles);
        Files.write(Path.of("notice-"+count+".json"),result.getResponse().getContentAsByteArray());
    }

    @ParameterizedTest(name = "model({0})") @ValueSource(ints = {0, 1})
    void model(int size) throws Exception {
        var models = mock(ModelService.class);
        var field = StuModel.builder().pk(new StuModel.PK("sample","itemId"))
            .fieldName("Sample field").isHeader(true).build();
        when(models.getModel("sample")).thenReturn(new ModelService.ModelDetailsDto(
            StuModelHeader.builder().modelId("sample").build(),
            size == 0 ? List.of() : List.of(field),List.of()));
        var result = MockMvcBuilders.standaloneSetup(new ModelController(models)).build()
            .perform(get("/api/studio/models/sample").accept("application/json"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.fields").isArray())
            .andExpect(jsonPath("$.data.fields.length()").value(size));
        if (size > 0) result.andExpect(jsonPath("$.data.fields[0].pk.fieldId").value("itemId"));
        Files.write(Path.of("model-"+size+".json"),result.andReturn().getResponse().getContentAsByteArray());
    }

    @ParameterizedTest(name = "choices({0})") @ValueSource(ints = {0, 1, 2})
    void choices(int size) throws Exception {
        var models = mock(ModelService.class);
        var headers = List.of(
            StuModelHeader.builder().modelId("sample").modelName("Sample").build(),
            StuModelHeader.builder().modelId("alpha").modelName("Alpha").build()
        ).subList(0, size);
        when(models.search(null, null)).thenReturn(headers);
        var response = MockMvcBuilders.standaloneSetup(new ModelController(models)).build()
            .perform(get("/api/studio/models").accept("application/json"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray())
            .andExpect(jsonPath("$.data.length()").value(size));
        verify(models).search(null, null);
        if (size > 0) response.andExpect(jsonPath("$.data[0].modelId").value("sample"));
        if (size > 1) response.andExpect(jsonPath("$.data[1].modelName").value("Alpha"));
        Files.write(Path.of("choices-"+size+".json"),response.andReturn().getResponse().getContentAsByteArray());
    }
}
