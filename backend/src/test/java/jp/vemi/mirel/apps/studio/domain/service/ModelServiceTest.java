package jp.vemi.mirel.apps.studio.domain.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import jp.vemi.mirel.apps.studio.domain.service.ModelService.CreateModelRequest;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModel;
import jp.vemi.mirel.apps.studio.modeler.domain.repository.StuModelHeaderRepository;
import jp.vemi.mirel.apps.studio.modeler.domain.service.StuModelService;
import jp.vemi.mirel.foundation.context.ExecutionContext;

@ExtendWith(MockitoExtension.class)
class ModelServiceTest {

    @Mock
    private StuModelService stuModelService;
    @Mock
    private StuModelHeaderRepository modelHeaderRepository;
    @Mock
    private ExecutionContext executionContext;
    @InjectMocks
    private ModelService modelService;

    @Test
    void createsNewHeaderWithAuditDataAndSavesDraftFields() {
        when(executionContext.getCurrentUserId()).thenReturn("user-1");
        List<StuModel> fields = List.of(StuModel.builder().fieldName("Order number").build());
        var request = new CreateModelRequest("orders", "Orders", "transaction", null, "Orders draft", true, fields);

        var header = modelService.create(request);

        assertEquals("orders", header.getModelId());
        assertEquals("DRAFT", header.getStatus());
        assertEquals("transaction", header.getModelType());
        assertTrue(header.getIsHidden());
        assertNull(header.getVersion());
        assertEquals("user-1", header.getCreatedBy());
        assertEquals("user-1", header.getUpdatedBy());
        assertNotNull(header.getCreatedAt());
        assertNotNull(header.getUpdatedAt());
        verify(stuModelService).saveHeader(header);
        verify(stuModelService).updateDraft("orders", "Orders", "Orders draft", fields);
    }

    @Test
    void rejectsDuplicateWithoutChangingTheExistingModel() {
        when(executionContext.getCurrentUserId()).thenReturn("user-1");
        when(modelHeaderRepository.existsById("orders")).thenReturn(true);
        var request = new CreateModelRequest("orders", "Duplicate", "master", null, null, null, null);

        assertThrows(IllegalArgumentException.class, () -> modelService.create(request));
        verifyNoInteractions(stuModelService);
    }
}
