/*
 * Copyright(c) 2015-2020 mirelplatform.
 */
package jp.vemi.mirel.apps.mste.domain.service;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jp.vemi.framework.util.SanitizeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jp.vemi.framework.config.StorageConfig;
import jp.vemi.ste.domain.engine.StencilSource;
import jp.vemi.framework.storage.StorageService;
import jp.vemi.framework.util.FileUtil;
import jp.vemi.mirel.apps.mste.domain.dto.LoadStencilParameter;
import jp.vemi.mirel.apps.mste.domain.dto.LoadStencilResult;
import jp.vemi.mirel.apps.mste.domain.dto.SaveStencilParameter;
import jp.vemi.mirel.apps.mste.domain.dto.SaveStencilResult;
import jp.vemi.mirel.apps.mste.domain.dto.StencilConfigDto;
import jp.vemi.mirel.apps.mste.domain.dto.StencilFileDto;
import jp.vemi.mirel.apps.mste.domain.dto.StencilVersionDto;
import jp.vemi.mirel.foundation.web.api.dto.ApiRequest;
import jp.vemi.mirel.foundation.web.api.dto.ApiResponse;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml.Stencil.Config;

/**
 * {@link StencilEditorService} の実装
 */
@Service
@Transactional
public class StencilEditorServiceImp implements StencilEditorService {

    private static final Logger logger = LoggerFactory.getLogger(StencilEditorServiceImp.class);

    @Autowired
    private StencilRevisionStore store;
    @Autowired(required=false)
    private JdbcStencilRevisionAuthority durable;
    private final ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    @Autowired
    private StorageService storageService;

    /**
     * {@inheritDoc}
     */
    @Override
    public ApiResponse<LoadStencilResult> loadStencil(ApiRequest<LoadStencilParameter> parameter) {
        ApiResponse<LoadStencilResult> response = ApiResponse.<LoadStencilResult>builder().build();

        try {
            LoadStencilParameter param = parameter.getModel();
            String stencilId = param.getStencilId();
            String serial = param.getSerial();

            var source = StencilSource.resolve(stencilId, serial, resolver,durable);
            List<StencilFileDto> files = new ArrayList<>();
            for (var entry : source.files().entrySet()) {
                String path = entry.getKey();
                String name = Path.of(path).getFileName().toString();
                try (InputStream input = entry.getValue().getInputStream()) {
                    String content = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(input.readAllBytes())).toString();
                    if (content.indexOf(0) >= 0) throw new IOException("UTF-8 テキストのみ編集できます: " + path);
                    files.add(StencilFileDto.builder().path(path).name(name).content(content)
                            .type(classifyFileType(name)).language(getLanguageMode(name))
                            .isEditable(isEditable(name)).build());
                }
            }
            String yamlContent = files.stream().filter(f -> f.getPath().equals(StencilSource.SETTINGS))
                    .findFirst().orElseThrow().getContent();
            StencilConfigDto config = parseStencilConfig(yamlContent, stencilId, serial);

            // バージョン履歴取得
            List<StencilVersionDto> versions = loadVersionHistory(stencilId);

            LoadStencilResult result = LoadStencilResult.builder()
                    .config(config)
                    .files(files)
                    .versions(versions)
                    .build();

            response.setData(result);

        } catch (Exception e) {
            logger.error("ステンシル読込エラー", e);
            response.addError("ステンシル読込エラー: " + e.getMessage());
        }

        return response;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ApiResponse<SaveStencilResult> saveStencil(ApiRequest<SaveStencilParameter> parameter) {
        ApiResponse<SaveStencilResult> response = ApiResponse.<SaveStencilResult>builder().build();

        try {
            SaveStencilParameter param = parameter.getModel();

            String newSerial = store.save(param);
            SaveStencilResult result = SaveStencilResult.builder()
                    .newSerial(newSerial)
                    .success(true)
                    .build();

            response.setData(result);
            response.addMessage("保存しました: " + newSerial);

        } catch (Exception e) {
            logger.error("ステンシル保存エラー", e);
            response.addError(e instanceof IllegalArgumentException ? "保存エラー: " + e.getMessage()
                    : "ステンシルを保存できません。定義とファイルを確認してください。");
        }

        return response;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ApiResponse<List<StencilVersionDto>> getVersionHistory(String stencilId) {
        ApiResponse<List<StencilVersionDto>> response = ApiResponse.<List<StencilVersionDto>>builder().build();

        try {
            List<StencilVersionDto> versions = loadVersionHistory(stencilId);
            response.setData(versions);

        } catch (Exception e) {
            logger.error("バージョン履歴取得エラー", e);
            response.addError("バージョン履歴取得エラー: " + e.getMessage());
        }

        return response;
    }

    /**
     * YAMLからStencilConfigDtoをパース
     */
    private StencilConfigDto parseStencilConfig(String yamlContent, String stencilId, String serial) {
        var config = StencilSettingsReader.read(yamlContent).getStencil().getConfig();
        return StencilConfigDto.builder()
                .id(stencilId)
                .name(config.getName())
                .categoryId(config.getCategoryId())
                .categoryName(config.getCategoryName())
                .serial(serial)
                .lastUpdate(config.getLastUpdate())
                .lastUpdateUser(config.getLastUpdateUser())
                .description(config.getDescription())
                .useCase(config.getUseCase())
                .icon(config.getIcon())
                .tags(config.getTags())
                .build();
    }

    private List<StencilVersionDto> loadVersionHistory(String stencilId) throws IOException {
        List<StencilVersionDto> versions = new ArrayList<>();
        for (String serial : StencilSource.versions(stencilId, resolver,durable)) {
            Resource settings = StencilSource.resolve(stencilId, serial, resolver,durable).settings();
            versions.add(StencilVersionDto.builder().serial(serial)
                    .createdAt(java.time.Instant.ofEpochMilli(settings.lastModified()).toString())
                    .isActive(versions.isEmpty()).build());
        }
        return versions;
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ApiResponse<Void> saveCommonSettings(String categoryId, String text) {
        var response = new ApiResponse<Void>();
        try {
            store.saveCommon(categoryId, text);
            response.addMessage("カテゴリ共通設定を保存しました");
        } catch (Exception e) {
            response.addError("共通設定の保存に失敗しました: " + e.getMessage());
        }
        return response;
    }

    /**
     * ファイル種別を判定
     */
    private String classifyFileType(String fileName) {
        if ("stencil-settings.yml".equals(fileName)) {
            return "stencil-settings";
        } else if (fileName.endsWith("_stencil-settings.yml")) {
            return "category-settings";
        } else if (".gitkeep".equals(fileName)) {
            return "gitkeep";
        } else if (fileName.endsWith(".ftl")) {
            return "template";
        } else {
            return "other";
        }
    }

    /**
     * 言語モードを取得
     */
    private String getLanguageMode(String fileName) {
        String ext = fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase();

        return switch (ext) {
            case "yml", "yaml" -> "yaml";
            case "ftl" -> "freemarker";
            case "java" -> "java";
            case "js" -> "javascript";
            case "ts" -> "typescript";
            case "json" -> "json";
            default -> "text";
        };
    }

    /**
     * 編集可能か判定
     */
    private boolean isEditable(String fileName) {
        return !".gitkeep".equals(fileName);
    }

    /**
     * 作成日時を取得
     */
    private String getCreatedDate(Path path) {
        try {
            return Files.getLastModifiedTime(path).toString();
        } catch (IOException e) {
            return LocalDateTime.now().toString();
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public ApiResponse<Map<String, Object>> listStencils(String categoryId) {
        ApiResponse<Map<String, Object>> response = ApiResponse.<Map<String, Object>>builder().build();

        try {
            // ストレージレイヤーから全ステンシル設定ファイルを収集
            List<String> stencilFiles = collectStencilSettingsFromLayers();

            // カテゴリマップ（categoryId -> categoryName）
            Map<String, String> categoryMap = new LinkedHashMap<>();
            // ステンシルマップ（stencilId -> List<Config>）
            Map<String, List<Config>> stencilMap = new LinkedHashMap<>();
            Map<String, Config> latestDurable = new HashMap<>();

            // Durable user records precede lower layers; catalog metadata does not load their archives.
            if (durable != null) for (var revision : durable.catalog()) {
                var config=StencilSettingsReader.read(revision.settings()).getStencil().getConfig();
                config.setId(revision.id()); config.setSerial(revision.serial());
                if (!StringUtils.isEmpty(config.getCategoryId())) categoryMap.putIfAbsent(config.getCategoryId(),config.getCategoryName());
                stencilMap.computeIfAbsent(revision.id(),k -> new ArrayList<>()).add(config);
                latestDurable.putIfAbsent(revision.id(),config);
            }
            // YAMLファイルを解析
            for (String filePath : stencilFiles) {
                try {
                    StencilSettingsYml settings = loadStencilSettings(filePath);
                    if (settings == null || settings.getStencil() == null
                            || settings.getStencil().getConfig() == null) {
                        continue;
                    }

                    Config config = settings.getStencil().getConfig();

                    // フォルダ名を正として、ディレクトリ構造から抽出して上書き
                    String serialFromPath = extractSerialFromPath(filePath);
                    String stencilIdFromPath = extractStencilIdFromPath(filePath);

                    if (serialFromPath != null) {
                        logger.debug("Extracted serial from path: {} -> {}", SanitizeUtil.forLog(filePath),
                                SanitizeUtil.forLog(serialFromPath));
                        config.setSerial(serialFromPath);
                    } else {
                        logger.warn("Failed to extract serial from path: {}", SanitizeUtil.forLog(filePath));
                    }

                    if (stencilIdFromPath != null) {
                        logger.debug("Extracted stencilId from path: {} -> {}", SanitizeUtil.forLog(filePath),
                                SanitizeUtil.forLog(stencilIdFromPath));
                        config.setId(stencilIdFromPath);
                    } else {
                        logger.warn("Failed to extract stencilId from path: {}", SanitizeUtil.forLog(filePath));
                    }

                    // カテゴリ情報を収集
                    if (!StringUtils.isEmpty(config.getCategoryId())) {
                        categoryMap.putIfAbsent(config.getCategoryId(), config.getCategoryName());
                    }

                    // ステンシル情報を収集（バージョンごとにグループ化）
                    String stencilId = config.getId();
                    var known=stencilMap.computeIfAbsent(stencilId,k -> new ArrayList<>());
                    if (known.stream().noneMatch(v -> java.util.Objects.equals(v.getSerial(),config.getSerial()))) known.add(config);

                } catch (Exception e) {
                    logger.warn("Failed to parse stencil settings: {}", SanitizeUtil.forLog(filePath), e);
                }
            }

            // カテゴリフィルタリング適用
            final String filterCategoryId = categoryId;
            if (filterCategoryId != null) {
                stencilMap.entrySet().removeIf(entry -> {
                    if (entry.getValue().isEmpty())
                        return true;
                    Config firstConfig = entry.getValue().get(0);
                    return !filterCategoryId.equals(firstConfig.getCategoryId());
                });
            }

            // カテゴリ一覧を作成
            List<Map<String, Object>> categories = categoryMap.entrySet().stream()
                    .map(entry -> {
                        String catId = entry.getKey();
                        long count = stencilMap.values().stream()
                                .filter(configs -> !configs.isEmpty() && catId.equals(configs.get(0).getCategoryId()))
                                .count();

                        Map<String, Object> category = new LinkedHashMap<>();
                        category.put("id", catId);
                        category.put("name", entry.getValue() != null ? entry.getValue() : catId);
                        category.put("stencilCount", count);
                        return category;
                    })
                    .collect(Collectors.toList());

            // ステンシル一覧を作成（各ステンシルの最新バージョン情報）
            List<Map<String, Object>> stencils = stencilMap.entrySet().stream()
                    .map(entry -> {
                        String stencilId = entry.getKey();
                        List<Config> versions = entry.getValue();

                        // 最新バージョンを取得（serialNoでソート）
                        Config latest = latestDurable.get(stencilId);
                        if (latest == null) latest = versions.stream()
                                .max((a, b) -> {
                                    String serialA = a.getSerial() != null ? a.getSerial() : "";
                                    String serialB = b.getSerial() != null ? b.getSerial() : "";
                                    return serialA.compareTo(serialB);
                                })
                                .orElse(versions.get(0));

                        Map<String, Object> stencil = new LinkedHashMap<>();
                        stencil.put("id", stencilId);
                        stencil.put("name", latest.getName() != null ? latest.getName() : stencilId);
                        stencil.put("categoryId", latest.getCategoryId() != null ? latest.getCategoryId() : "");
                        stencil.put("categoryName", latest.getCategoryName() != null ? latest.getCategoryName() : "");
                        stencil.put("serial", latest.getSerial() != null ? latest.getSerial() : "");
                        stencil.put("latestSerial", latest.getSerial() != null ? latest.getSerial() : "");
                        stencil.put("lastUpdate", latest.getLastUpdate() != null ? latest.getLastUpdate() : "");
                        stencil.put("lastUpdateUser",
                                latest.getLastUpdateUser() != null ? latest.getLastUpdateUser() : "");
                        stencil.put("description", latest.getDescription() != null ? latest.getDescription() : "");
                        stencil.put("useCase", latest.getUseCase());
                        stencil.put("icon", latest.getIcon());
                        stencil.put("tags", latest.getTags());
                        stencil.put("versionCount", versions.stream().map(Config::getSerial).distinct().count());
                        return stencil;
                    })
                    .collect(Collectors.toList());

            response.setData(Map.of(
                    "categories", categories,
                    "stencils", stencils));

        } catch (Exception e) {
            logger.error("Failed to list stencils", e);
            response.addError("ステンシル一覧の取得に失敗しました: " + e.getMessage());
        }

        return response;
    }

    /**
     * ファイルパスからstencilId（カテゴリ + ステンシル名）を抽出
     * 
     * 例: /path/to/user/ebuilder/usermodule-biz300/230317A/stencil-settings.yml
     * → /ebuilder/usermodule-biz300
     */
    private String extractStencilIdFromPath(String filePath) {
        try {
            String cleanPath = filePath;

            // classpathリソースの前処理
            if (filePath.startsWith("classpath:")) {
                cleanPath = filePath.substring("classpath:".length());
                if (cleanPath.startsWith("file:")) {
                    cleanPath = cleanPath.substring("file:".length());
                }
            }

            Path path = Paths.get(cleanPath);

            // stencil-settings.ymlの親ディレクトリ = serial
            // さらにその親 = stencil name
            // さらにその親 = category
            Path serialDir = path.getParent(); // .../ serial/
            if (serialDir == null)
                return null;

            Path stencilDir = serialDir.getParent(); // .../ stencilName/
            if (stencilDir == null)
                return null;

            Path categoryDir = stencilDir.getParent(); // .../ category/
            if (categoryDir == null)
                return null;

            if (!filePath.startsWith("classpath:")) {
                for (String layer : List.of(StorageConfig.getUserStencilDir(), StorageConfig.getStandardStencilDir())) {
                    Path base = Path.of(layer).toAbsolutePath().normalize();
                    if (stencilDir.toAbsolutePath().startsWith(base))
                        return "/" + base.relativize(stencilDir.toAbsolutePath()).toString().replace('\\','/');
                }
            }
            return null; // classpath samples declare their logical ID in YAML
        } catch (Exception e) {
            logger.warn("Failed to extract stencilId from path: {}", SanitizeUtil.forLog(filePath), e);
        }
        return null;
    }

    /**
     * ファイルパスからserial（親ディレクトリ名）を抽出
     * 
     * 例:
     * /path/to/stencil/user/ebuilder/usermodule-biz200/191207A/stencil-settings.yml
     * → 191207A
     */
    private String extractSerialFromPath(String filePath) {
        try {
            // classpathリソースの場合
            if (filePath.startsWith("classpath:")) {
                String resourcePath = filePath.substring("classpath:".length());
                if (resourcePath.startsWith("file:")) {
                    resourcePath = resourcePath.substring("file:".length());
                }
                Path path = Paths.get(resourcePath);
                // 親ディレクトリの名前を取得
                Path parentDir = path.getParent();
                if (parentDir != null) {
                    return parentDir.getFileName().toString();
                }
            } else {
                // ファイルシステムの場合
                Path path = Paths.get(filePath);
                // stencil-settings.ymlの親ディレクトリ名 = serial
                Path parentDir = path.getParent();
                if (parentDir != null) {
                    return parentDir.getFileName().toString();
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to extract serial from path: {}", SanitizeUtil.forLog(filePath), e);
        }
        return null;
    }

    /**
     * ストレージレイヤーから全ステンシル設定ファイルを収集
     */
    private List<String> collectStencilSettingsFromLayers() {
        List<String> allFiles = new ArrayList<>();

        // user/standardレイヤーからファイルシステムで検索
        String[] layerDirs = {
                durable == null ? StorageConfig.getUserStencilDir() : null,
                StorageConfig.getStandardStencilDir()
        };

        for (String layerDir : layerDirs) {
            if (layerDir == null || layerDir.isBlank()) continue;
            File dir = new File(layerDir);
            if (dir.exists() && dir.isDirectory()) {
                List<String> layerFiles = FileUtil.findByFileName(layerDir, "stencil-settings.yml");
                allFiles.addAll(layerFiles);
                logger.debug("Found {} stencil files in {}", layerFiles.size(), layerDir);
            }
        }

        // samplesレイヤー（classpath）から検索
        collectClasspathStencils(allFiles);

        logger.info("Total stencil files collected: {}", allFiles.size());
        return allFiles;
    }

    /**
     * classpathからサンプルステンシルを収集
     */
    private void collectClasspathStencils(List<String> allFiles) {
        try {
            String samplesDir = StorageConfig.getSamplesStencilDir();
            if (samplesDir != null && samplesDir.startsWith("classpath:")) {
                String pattern = samplesDir.replace("classpath:", "classpath*:") + "/**/stencil-settings.yml";

                ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
                Resource[] resources = resolver.getResources(pattern);

                for (Resource resource : resources) {
                    try {
                        // classpathリソースは特殊な識別子で保存
                        allFiles.add("classpath:" + resource.getURI().toString());
                        logger.debug("Found classpath stencil: {}", resource.getURI());
                    } catch (IOException e) {
                        logger.warn("Failed to get URI for resource: {}", resource, e);
                    }
                }

                logger.debug("Found {} stencil files in classpath", resources.length);
            }
        } catch (Exception e) {
            logger.error("Failed to collect classpath stencils", e);
        }
    }

    /**
     * ステンシル設定ファイルを読み込む
     */
    private StencilSettingsYml loadStencilSettings(String filePath) {
        try {
            if (filePath.startsWith("classpath:")) {
                // classpathリソースの処理
                String resourcePath = filePath.substring("classpath:".length());
                Resource resource = resolver.getResource(resourcePath);
                if (resource.exists()) {
                    try (InputStream is = resource.getInputStream()) {
                        return StencilSettingsReader.read(is);
                    }
                }
            } else {
                // ファイルシステムの処理 - StorageService経由 or ローカル
                if (storageService.exists(filePath)) {
                    try (InputStream is = storageService.getInputStream(filePath)) {
                        return StencilSettingsReader.read(is);
                    }
                }
                File file = new File(filePath);
                if (file.exists()) {
                    try (InputStream is = Files.newInputStream(file.toPath())) {
                        return StencilSettingsReader.read(is);
                    }
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to load stencil settings from: {}", SanitizeUtil.forLog(filePath), e);
        }
        return null;
    }
}
