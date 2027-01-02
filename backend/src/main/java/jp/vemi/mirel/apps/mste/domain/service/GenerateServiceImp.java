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
import org.springframework.util.CollectionUtils;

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

    @Autowired(required=false)
    private JdbcStencilRevisionAuthority durable;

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
            List<String> errs = validateIdentity(once);
            if (false == CollectionUtils.isEmpty(errs)) {
                // has err
                resp.addErrors(errs);
                return;
            }

            // prepare.
            String filePath;
            try {
                var context = SteContext.newSteContext(once);
                TemplateEngineProcessor engine = TemplateEngineProcessor.create(context, resourcePatternResolver,durable);
                var errors = engine.validateInputs();
                if (!errors.isEmpty()) {
                    resp.addErrors(errors);
                    return;
                }
                for (var field : engine.getStencilSettings().getInputs()) {
                    if (!"file".equals(field.get("type"))) continue;
                    Object value = context.get(field.get("id"));
                    if (!(value instanceof String id) || id.isBlank()) continue;
                    var data = file(id, resp);
                    if (!resp.getErrors().isEmpty()) return;
                    if (data.keySet().stream().anyMatch(context::containsKey)) {
                        resp.addError("Excelのモデル名が入力項目と重複しています");
                        return;
                    }
                    engine.appendContext(data);
                }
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

    /**
     * validate. <br/>
     * 
     * @param param
     *            パラメータ
     * @return メッセージ一覧
     */
    public List<String> validate(Map<String, Object> param) {

        List<String> errors = validateIdentity(param);
        if (!errors.isEmpty()) return errors;
        try {
            return TemplateEngineProcessor.create(SteContext.newSteContext(param), resourcePatternResolver,durable).validateInputs();
        } catch (RuntimeException e) {
            errors.add(e.getMessage());
            return errors;
        }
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
