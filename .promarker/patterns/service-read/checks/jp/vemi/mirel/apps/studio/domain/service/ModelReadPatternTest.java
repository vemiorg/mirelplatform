package jp.vemi.mirel.apps.studio.domain.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import jp.vemi.mirel.apps.studio.domain.dao.entity.StuFlow;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModel;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModelHeader;
import jp.vemi.mirel.apps.studio.modeler.domain.repository.StuModelHeaderRepository;
import jp.vemi.mirel.apps.studio.modeler.domain.service.StuModelService;

class ModelReadPatternTest {
    private static final String MODEL_ID = "model-a";
    private final StuModelService models = mock(StuModelService.class);
    private final FlowManageService flows = mock(FlowManageService.class);
    private final ModelService service = new ModelService(models, mock(StuModelHeaderRepository.class),
            flows, mock(ReleaseService.class), new ObjectMapper());
    private final StuModelHeader header = StuModelHeader.builder().modelId(MODEL_ID).build();

    @Test
    void combinesHeaderFieldsAndFlowsForTheSameModel() {
        var field = StuModel.builder().fieldName("field-a").build();
        var flow = new StuFlow();
        flow.setModelId(MODEL_ID);
        flow.setFlowId("flow-a");
        when(models.findHeader(MODEL_ID)).thenReturn(header);
        when(models.findModels(MODEL_ID)).thenReturn(List.of(field));
        when(flows.getFlowsByModelId(MODEL_ID)).thenReturn(List.of(flow));

        var result = service.getModel(MODEL_ID);
        assertEquals(header, result.header());
        assertEquals(List.of(field), result.fields());
        assertEquals(List.of(flow), result.flows());
    }

    @Test
    void keepsHeaderWhenBothCollectionsAreEmpty() {
        when(models.findHeader(MODEL_ID)).thenReturn(header);
        when(models.findModels(MODEL_ID)).thenReturn(List.of());
        when(flows.getFlowsByModelId(MODEL_ID)).thenReturn(List.of());

        var result = service.getModel(MODEL_ID);
        assertEquals(header, result.header());
        assertEquals(List.of(), result.fields());
        assertEquals(List.of(), result.flows());
    }

    @Test
    void flowFailureIsNotAnEmptySuccess() {
        when(models.findHeader(MODEL_ID)).thenReturn(header);
        when(models.findModels(MODEL_ID)).thenReturn(List.of());
        when(flows.getFlowsByModelId(MODEL_ID)).thenThrow(new IllegalStateException("sample failure"));
        assertThrows(IllegalStateException.class, () -> service.getModel(MODEL_ID));
    }
}
