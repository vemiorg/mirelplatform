package jp.vemi.mirel.apps.studio.modeler.domain.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModel;
import jp.vemi.mirel.apps.studio.modeler.domain.entity.StuModelHeader;
import jp.vemi.mirel.apps.studio.modeler.domain.repository.StuModelHeaderRepository;
import jp.vemi.mirel.apps.studio.modeler.domain.repository.StuModelRepository;
import jp.vemi.mirel.foundation.context.ExecutionContext;
import jp.vemi.mirel.foundation.feature.TenantContext;
import lombok.RequiredArgsConstructor;

@Service
@Transactional
@RequiredArgsConstructor
public class StuModelService {

    private final StuModelRepository schDicModelRepository;
    private final StuModelHeaderRepository schDicModelHeaderRepository;
    private final ExecutionContext executionContext;

    public List<StuModel> findModels(String modelId) {
        return schDicModelRepository.findByPk_ModelIdAndTenantId(modelId, currentTenantId());
    }

    public StuModelHeader findHeader(String modelId) {
        return schDicModelHeaderRepository.findByModelIdAndTenantId(modelId, currentTenantId()).orElse(null);
    }

    public void saveModel(List<StuModel> models) {
        String tenantId = TenantContext.getTenantId();
        models.forEach(model -> {
            if (model.getTenantId() == null) {
                model.setTenantId(tenantId);
            } else if (!model.getTenantId().equals(tenantId)) {
                throw new SecurityException("Cannot save model field for another tenant");
            }
        });
        schDicModelRepository.saveAll(models);
    }

    public void saveHeader(StuModelHeader header) {
        String tenantId = currentTenantId();
        if (header.getTenantId() == null) {
            header.setTenantId(tenantId);
        }
        // Ensure we are not overwriting another tenant's header
        if (schDicModelHeaderRepository.existsById(header.getModelId())) {
            schDicModelHeaderRepository.findByModelIdAndTenantId(header.getModelId(), tenantId)
                    .orElseThrow(() -> new SecurityException("Access denied to model header: " + header.getModelId()));
        }
        schDicModelHeaderRepository.save(header);
    }

    public StuModelHeader createDraft(String name, String description) {
        StuModelHeader model = new StuModelHeader();
        model.setModelId(java.util.UUID.randomUUID().toString());
        model.setModelName(name);
        model.setDescription(description);
        model.setStatus("DRAFT");
        model.setModelType("ENTITY");
        model.setTenantId(TenantContext.getTenantId());
        model.setVersion(1);
        return schDicModelHeaderRepository.save(model);
    }

    public void updateDraft(String modelId, String name, String description, List<StuModel> fields) {
        String tenantId = currentTenantId();
        StuModelHeader model = schDicModelHeaderRepository.findByModelIdAndTenantId(modelId, tenantId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Model not found: " + modelId));

        if ("PUBLISHED".equals(model.getStatus())) {
            throw new IllegalStateException("Cannot update published model. Create a new version.");
        }

        model.setModelName(name);
        model.setDescription(description);
        schDicModelHeaderRepository.save(model);

        // Replace fields
        List<StuModel> existingFields = schDicModelRepository.findByPk_ModelIdAndTenantId(modelId, tenantId);
        Map<String, StuModel> previousFields = existingFields.stream()
                .collect(Collectors.toMap(field -> field.getPk().getFieldId(), Function.identity()));
        schDicModelRepository.deleteAll(existingFields);
        if (!existingFields.isEmpty()) {
            schDicModelRepository.flush();
        }

        LocalDateTime now = LocalDateTime.now();
        fields.forEach(field -> {
            if (field.getPk() == null) {
                field.setPk(new StuModel.PK());
            }
            field.getPk().setModelId(modelId);
            if (field.getPk().getFieldId() == null) {
                field.getPk().setFieldId(java.util.UUID.randomUUID().toString());
            }
            field.setTenantId(tenantId);
            field.setVersion(null);
            StuModel previousField = previousFields.get(field.getPk().getFieldId());
            field.setCreatedAt(previousField == null ? now : previousField.getCreatedAt());
            field.setCreatedBy(previousField == null ? model.getUpdatedBy() : previousField.getCreatedBy());
            field.setUpdatedAt(now);
            field.setUpdatedBy(model.getUpdatedBy());
        });
        schDicModelRepository.saveAll(fields);
    }

    public List<StuModelHeader> findAll() {
        return schDicModelHeaderRepository.findByTenantId(currentTenantId());
    }

    public void publish(String modelId) {
        String tenantId = TenantContext.getTenantId();
        StuModelHeader model = schDicModelHeaderRepository.findByModelIdAndTenantId(modelId, tenantId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Model not found: " + modelId));
        // TODO: Call SchemaEngine to create table
        model.setStatus("PUBLISHED");
        schDicModelHeaderRepository.save(model);
    }

    public void deleteModel(String modelId) {
        String tenantId = TenantContext.getTenantId();
        // Delete header
        schDicModelHeaderRepository.deleteByModelIdAndTenantId(modelId, tenantId);
        // Delete fields
        List<StuModel> fields = schDicModelRepository.findByPk_ModelIdAndTenantId(modelId, tenantId);
        schDicModelRepository.deleteAll(fields);
    }

    private String currentTenantId() {
        String tenantId = TenantContext.getTenantId();
        if (tenantId != null) {
            return tenantId;
        }
        tenantId = executionContext.getCurrentTenantId();
        if (tenantId == null) {
            throw new AccessDeniedException("No active Studio tenant");
        }
        return tenantId;
    }
}
