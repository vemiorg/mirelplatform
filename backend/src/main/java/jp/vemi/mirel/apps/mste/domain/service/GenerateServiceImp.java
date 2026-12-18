/*
 * Copyright(c) 2019 mirelplatform All right reserved.
 */
package jp.vemi.mirel.apps.mste.domain.service;

import java.io.File;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jp.vemi.framework.exeption.MessagingException;
import jp.vemi.framework.storage.StorageService;
import jp.vemi.framework.util.InstanceUtil;
import jp.vemi.mirel.apps.mste.domain.dto.GenerateParameter;
import jp.vemi.mirel.apps.mste.domain.dto.GenerateResult;
import jp.vemi.mirel.foundation.abst.dao.entity.FileManagement;
import jp.vemi.mirel.foundation.abst.dao.repository.FileManagementRepository;
import jp.vemi.mirel.foundation.feature.files.service.FileRegisterService;
import jp.vemi.mirel.foundation.web.api.dto.ApiRequest;
import jp.vemi.mirel.foundation.web.api.dto.ApiResponse;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.engine.TemplateEngineProcessor;
import jp.vemi.ste.domain.engine.StructureReader;

/**
 * {@link GenerateService} の具象です。
 */
@Service
@Transactional
public class GenerateServiceImp implements GenerateService {

    @Autowired
    protected FileRegisterService fileRegisterService;
    /** {@link FileManagementRepository} */
    @Autowired
    protected FileManagementRepository fileManagementRepository;

    /** Spring標準のリソース検索機能 */
    @Autowired
    protected ResourcePatternResolver resourcePatternResolver;

    @Autowired
    protected StorageService storageService;

    /**
     * {@inheritDoc}
     */
    @Override
    public ApiResponse<GenerateResult> invoke(ApiRequest<GenerateParameter> parameter) {

        ApiResponse<GenerateResult> resp = ApiResponse.<GenerateResult>builder().build();

        List<Pair<String, String>> retItems = Lists.newArrayList();
        parameter.getModel().params.stream().forEach(item -> {

            Map<String, Object> once = InstanceUtil.forceCast(item.get("content"));
            String filePath;
            try {
                var engine = prepare(once, resp);
                if (engine == null) return;
                filePath = engine.execute();
            } catch (MessagingException e) {
                resp.addErrors(e.messages);
                return;
            } catch (Exception e) {
                resp.addError(e.getLocalizedMessage());
                return;
            }

            // register fileitem.
            Pair<String, String> file = fileRegisterService.register(new File(filePath), true);

            retItems.add(file);

        });

        resp.setData(GenerateResult.builder().files(retItems).build());

        return resp;

    }

    protected Map<String, Object> file(final String fileId, ApiResponse<GenerateResult> resp) {

        Map<String, Object> once = Maps.newHashMap();
        FileManagement item;
        try {
            item = fileManagementRepository.findById(fileId).get();
        } catch (NoSuchElementException e) {
            resp.addError("ファイルが見つかりません。ファイル管理ID：" + fileId);
            return once;
        }

        // file record is null.
        if (null == item) {
            resp.addError("ファイルが見つかりません。ファイル管理ID：" + fileId);
            return once;
        }

        StructureReader sreader = new StructureReader();
        Map<String, List<Map<String, Object>>> tac;
        try {
            // StorageService経由 or ローカルで読み込み
            if (storageService.exists(item.getFilePath())) {
                try (InputStream is = storageService.getInputStream(item.getFilePath())) {
                    tac = sreader.read(is);
                }
            } else {
                tac = sreader.read(item.getFilePath());
            }
        } catch (Exception e) {
            resp.addError("ファイル読み込みエラー: " + fileId);
            return once;
        }
        for (Map.Entry<String, List<Map<String, Object>>> entry : tac.entrySet()) {
            once.put(entry.getKey(), entry.getValue());
        }

        return once;
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> validate(Map<String, Object> param) {
        var response = new ApiResponse<GenerateResult>();
        try {
            prepare(param, response);
        } catch (MessagingException e) {
            response.addErrors(e.messages);
        } catch (Exception e) {
            response.addError("ステンシルまたは入力を確認できません");
        }
        return response.getErrors();
    }

    /** Shared preflight. Only invoke() renders and registers the result. */
    private TemplateEngineProcessor prepare(Map<String, Object> values, ApiResponse<GenerateResult> response)
            throws Exception {
        response.addErrors(validateIdentity(values));
        if (!response.getErrors().isEmpty()) return null;
        var context = SteContext.newSteContext(values);
        var engine = TemplateEngineProcessor.create(context, resourcePatternResolver);
        response.addErrors(engine.validateInputs());
        if (!response.getErrors().isEmpty()) return null;
        for (var field : engine.getStencilSettings().getInputs()) {
            if (!"file".equals(field.get("type"))) continue;
            Object value = context.get(field.get("id"));
            if (!(value instanceof String id) || id.isBlank()) continue;
            var data = file(id, response);
            if (!response.getErrors().isEmpty()) return null;
            if (data.keySet().stream().anyMatch(context::containsKey)) {
                response.addError("Excelのモデル名が入力項目と重複しています");
                return null;
            }
            engine.appendContext(data);
        }
        return engine;
    }

    private List<String> validateIdentity(Map<String,Object> param) {
        List<String> valids = Lists.newArrayList();

        final Object stencilCanonicalNameObject = param.get("stencilCanonicalName");
        final String stencilCanonicalName = stencilCanonicalNameObject == null ? StringUtils.EMPTY
                : stencilCanonicalNameObject.toString();
        if (StringUtils.isEmpty(stencilCanonicalName) || "*".equals(stencilCanonicalName)) {
            valids.add("ステンシルが指定されていません。");
        }

        final Object serialNoObject = param.get("serialNo");
        final String serialNo = serialNoObject == null ? StringUtils.EMPTY : serialNoObject.toString();
        if (StringUtils.isEmpty(serialNo) || "*".equals(serialNo)) {
            valids.add("シリアルが指定されていません。");
        }

        return valids;
    }
}
