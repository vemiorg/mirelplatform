/*
 * Copyright(c) 2018 mirelplatform.
 */
package jp.vemi.ste.domain.engine;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.ArrayList;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.Maps;

import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.util.Assert;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.ConstructorException;

import freemarker.template.Configuration;
import freemarker.template.TemplateException;
import groovy.lang.Tuple3;
import jp.vemi.framework.exeption.MirelApplicationException;
import jp.vemi.framework.exeption.MirelSystemException;
import jp.vemi.framework.util.CloseableUtil;
import jp.vemi.framework.util.DateUtil;
import jp.vemi.framework.util.ModelUtil;
import jp.vemi.framework.util.ResourceUtil;
import jp.vemi.framework.util.StorageUtil;
import jp.vemi.framework.util.SanitizeUtil;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.ste.domain.DictionaryMetaData;
import jp.vemi.ste.domain.EngineBinds;
import jp.vemi.ste.domain.context.SteContext;
import jp.vemi.ste.domain.context.SteContext.StringContent;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;

/**
 * ロジックのテンプレートエンジンです。<br/>
 *
 * @author mirelplatform
 *
 */
public class TemplateEngineProcessor {

    /**
     * 共通バインド
     */
    public EngineBinds commonBinds = new EngineBinds();

    protected SteContext context;

    /** Spring標準のリソース検索機能 */
    protected ResourcePatternResolver resourcePatternResolver;

    /**
     * ResourcePatternResolverを設定（テスト用）
     */
    public void setResourcePatternResolver(ResourcePatternResolver resourcePatternResolver) {
        this.resourcePatternResolver = resourcePatternResolver;
    }

    protected Configuration cfg = null;
    protected static final String STENCIL_EXTENSION = ".ftl";
    protected static final String REGEX = "[0-9]{6}[A-Z]+";
    protected boolean isLegacy = true;

    private StencilSource source;
    private DurableStencilLayer durable;
    private StencilSettingsYml resolvedSettings;

    private static final Logger logger = LoggerFactory.getLogger(TemplateEngineProcessor.class);

    /**
     * default constructor.
     * 
     * @param context
     *            {@link SteContext}
     * @return instance
     */
    public static TemplateEngineProcessor create(final SteContext context) {
        return create(context, null);
    }

    /**
     * constructor with ResourcePatternResolver.
     * 
     * @param context
     *            {@link SteContext}
     * @param resourcePatternResolver
     *            {@link ResourcePatternResolver}
     * @return instance
     */
    public static TemplateEngineProcessor create(final SteContext context,
            final ResourcePatternResolver resourcePatternResolver) {
        return create(context,resourcePatternResolver,null);
    }
    public static TemplateEngineProcessor create(final SteContext context,
            final ResourcePatternResolver resourcePatternResolver, DurableStencilLayer durable) {
        final TemplateEngineProcessor instance = new TemplateEngineProcessor();
        instance.durable=durable;

        // context.
        instance.context = context;

        instance.resourcePatternResolver = resourcePatternResolver != null ? resourcePatternResolver
                : new org.springframework.core.io.support.PathMatchingResourcePatternResolver();
        if (StringUtils.isNotEmpty(context.getStencilCanonicalName()) && !"*".equals(context.getStencilCanonicalName())) {
            context.put("stencilCanonicalName", StencilSource.canonical(context.getStencilCanonicalName()));
        }

        // decide serialNo (only stencil selected)
        if (false == StringUtils.isEmpty(instance.context.getStencilCanonicalName())
                && StringUtils.isEmpty(instance.context.getSerialNo())) {
            List<String> nya = instance.getSerialNos();
            Assert.notEmpty(nya, "使用可能なシリアルがありません。ステンシルを登録してください。");
            String serialNo = nya.get(0);
            context.put("serialNo", serialNo);
        }

        return instance;
    }

    /**
     * default constructor.
     * 
     * @return instance
     */
    public static TemplateEngineProcessor create() {
        return create(SteContext.standard());
    }

    public String execute() {
        final String generateId = createGenerateId();
        return execute(generateId);
    }

    /**
     * execute.
     * 
     * @return 生成結果Path
     */
    public String execute(final String generateId) {
        // Validate before creating output.
        final Tuple3<List<String>, List<String>, List<String>> validRets = validate();
        if (false == validRets.getV3().isEmpty()) {
            throw new MirelApplicationException(validRets.getV3());
        }


        if (isLegacy) parseTypes();
        prepareBind();
        List<String> names = getStencilTemplateFiles();
        if (names.isEmpty()) throw new MirelApplicationException(List.of("生成対象がありません"));
        String key = StringUtils.isEmpty(generateId) ? createGenerateId() : generateId;
        Path dir = StencilSource.safeResolve(Path.of(getOutputBaseStorageDir()), key);
        try {
            Files.createDirectories(dir.getParent());
            Files.createDirectory(dir);
            try {
                for (String name : names) {
                    File target = bindFileName(name, dir.toFile());
                    Files.createDirectories(target.toPath().getParent());
                    try (var writer = Files.newBufferedWriter(target.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW)) {
                        newTemplateFileSpec3(name).process(commonBinds, writer);
                    }
                }
            } catch (Exception e) {
                org.springframework.util.FileSystemUtils.deleteRecursively(dir);
                throw e;
            }
            return dir.toString();
        } catch (IOException | TemplateException e) {
            throw new MirelSystemException("生成に失敗しました: " + e.getMessage(), e);
        }
    }

    private List<String> getStencilTemplateFiles() {
        getStencilSettings();
        try {
            var files = source.files();
            boolean nested = files.keySet().stream().anyMatch(n -> n.startsWith("files/"));
            var loader = new freemarker.cache.StringTemplateLoader();
            List<String> names = new ArrayList<>();
            for (var entry : files.entrySet()) {
                String path = entry.getKey();
                if (path.equals(StencilSource.SETTINGS) || nested && !path.startsWith("files/")) continue;
                String name = nested ? path.substring("files/".length()) : path;
                if (name.endsWith(".gitkeep")) continue;
                try (var input = entry.getValue().getInputStream()) {
                    var text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(input.readAllBytes())).toString();
                    loader.putTemplate(name, text);
                }
                names.add(name);
            }
            cfg = StencilLegacyTemplateSecurity.configuration(loader);
            return names;
        } catch (IOException e) {
            throw new MirelSystemException("テンプレート読込エラー", e);
        }
    }

    protected static Map<String, String> getReferences(final List<Map<String, Object>> deadbs) {
        final Map<String, String> refs = Maps.newLinkedHashMap();

        for (final Map<String, Object> map : deadbs) {
            if (false == ObjectUtils.isEmpty(map.get("reference")) &&
                    false == ObjectUtils.isEmpty(map.get("id"))) {
                refs.put((String) map.get("id"), (String) map.get("reference"));
            }
        }

        return refs;
    }

    /**
     * validate. <br/>
     * 
     * @param storagePath
     *            ストレージ上のパス
     * @param stencilName
     *            ステンシル名
     */
    protected Tuple3<List<String>, List<String>, List<String>> validate() {

        return new Tuple3<>(List.of(), List.of(), validateInputs());
    }

    public List<String> validateInputs() {
        return StencilInputs.validate(getStencilSettings(), context);
    }

    public void appendContext(Map<String, Object> bind) {
        this.context.putAll(bind);
    }

    /**
     * 共通バインドを構築します。<br/>
     */
    protected void prepareBind() {
        commonBinds.put("dictionaryMetaData", new DictionaryMetaData(context));
        commonBinds.putAll(ModelUtil.createMap(context));
        commonBinds.putAll(context);

        // get stencil-settings
        final StencilSettingsYml settings = getStencilSettings();
        final List<Map<String, Object>> deadbs = settings.getStencilDeAndDd(); // 何回も取得すな･･･。

        final Map<String, String> refItems = getReferences(deadbs);
        refItems.entrySet().forEach(entry -> {

            if (commonBinds.containsKey(entry.getKey())) {
                // allready registed.
                return;
            }

            if (false == commonBinds.containsKey(entry.getValue())) {
                // reference value not found.
                return;
            }

            // copy reference value.
            commonBinds.put(entry.getKey(), commonBinds.get(entry.getValue()));
        });

    }

    /**
     * ファイル名にバインドをアタッチします。<br/>
     * 
     * @param templatePath
     * @param outputDir
     * @return
     */
    protected File bindFileName(final String stencilName, final File outputDir) {

        String fileName = stencilName;

        final EngineBinds binds = new EngineBinds(commonBinds);
        if (isLegacy) {
            appendSubInvoker(binds);
        }

        final Iterator<Entry<String, Object>> keys = binds.entrySet().iterator();
        while (keys.hasNext()) {
            final Entry<String, Object> entry = keys.next();
            fileName = replaceFileName(entry, fileName);
        }

        // remove converted .stencil file
        if (fileName.endsWith(STENCIL_EXTENSION)) {
            fileName = fileName.substring(0, fileName.length() - STENCIL_EXTENSION.length());
        }

        final File file = StencilSource.safeResolve(outputDir.toPath(), fileName).toFile();
        return file;
    }

    /**
     * append sub invoker.
     * 
     * @param binding
     */
    private void appendSubInvoker(final EngineBinds binding) {
        // keys のうち コンテンツ対象の展開
        for (final Entry<String, Object> entry : commonBinds.entrySet()) {
            if (entry.getValue() instanceof StringContent) {
                // StringContent
                ((StringContent) entry.getValue()).appendSubInvoker(entry.getKey(), binding);
            }
            // add more...
            // もうちょっとキレイに書きたい。
        }
    }

    /**
     * ファイル、ディレクトリの名前から、最初に出現するkeyにマッチする文字列にバインド変数をアタッチします。ファイル名を全て変換するには呼出元で再帰的に実行してください。
     * 
     * @param entry
     * @param fileName
     * @return 変換後のファイル名
     */
    private String replaceFileName(final Entry<String, Object> entry, final String fileName) {
        final Object value = entry.getValue();
        if (null == value) {
            return fileName;
        }

        final String replaceKey = StringUtils.join("_", entry.getKey(), "_");
        final String after = fileName.replace(replaceKey, value.toString());

        return after;
    }

    public freemarker.template.Template newTemplateFileSpec3(final String stencilName) {
        logger.debug("=== newTemplateFileSpec3: {} ===", SanitizeUtil.forLog(stencilName));

        // Validate.
        Assert.notNull(stencilName, "stencil name must not be null");

        try {
            return cfg.getTemplate(stencilName);
        } catch (IOException e) {
            throw new MirelSystemException("テンプレートを読み込めません: " + stencilName, e);
        }
    }

    public String getResourceWithParseLine(final String stencilFilePath) {
        final BufferedReader reader = new BufferedReader(ResourceUtil.newFileReader(stencilFilePath));
        String resource = reader.toString();
        CloseableUtil.close(reader);
        return resource;
    }

    public String getStencilAndSerialStorageDir() {
        // serialNo は "*" を許容する仕様のため、パス結合前に検証
        final String serial = context.getSerialNo();
        if (!StringUtils.isEmpty(serial) && !"*".equals(serial)) {
            SanitizeUtil.sanitizeIdentifierAllowWildcard(serial); // 実質 IDENTIFIER 検証
        }
        return getStencilStorageDir() + "/" + serial;
    }

    /**
     * Securely constructs a file path by validating that the resolved path
     * is within the expected base directory, preventing path traversal attacks.
     * 
     * @param baseDir
     *            Base directory path
     * @param userProvidedPath
     *            User-provided path component (already sanitized)
     * @return Secure File object
     * @throws IllegalArgumentException
     *             if path escapes base directory
     */
    private File constructSecurePath(String baseDir, String userProvidedPath) {
        try {
            Path basePath = Paths.get(baseDir).toRealPath();
            // Resolve and normalize the combined path
            Path resolvedPath = basePath.resolve(userProvidedPath.replaceFirst("^/", "")).normalize();

            // Verify the resolved path is within base directory
            if (!resolvedPath.startsWith(basePath)) {
                throw new IllegalArgumentException(
                        "Path traversal detected: resolved path escapes base directory");
            }

            return resolvedPath.toFile();
        } catch (IOException e) {
            // If base path doesn't exist or can't be resolved, fall back to regular File
            // construction
            // but still validate that the path doesn't contain suspicious patterns
            Path basePath = Paths.get(baseDir).normalize();
            Path resolvedPath = basePath.resolve(userProvidedPath.replaceFirst("^/", "")).normalize();

            if (!resolvedPath.startsWith(basePath)) {
                throw new IllegalArgumentException(
                        "Path traversal detected: resolved path escapes base directory");
            }

            return resolvedPath.toFile();
        }
    }

    public String getStencilStorageDir() {
        // validate.
        Assert.notNull(context, "context");
        Assert.hasText(context.getStencilCanonicalName(), "stencilCanonicalName must not be empty");
        // 正規名パス検証（先頭"/"、セグメントは識別子、.. や \\ 禁止）
        String sanitizedCanonicalName = SanitizeUtil.sanitizeCanonicalPath(context.getStencilCanonicalName());

        // レイヤー検索: user → standard の順で実際に存在するディレクトリを返す
        String[] layerDirs = {
                StorageConfig.getUserStencilDir(),
                StorageConfig.getStandardStencilDir()
        };

        for (String layerDir : layerDirs) {
            // Use secure path construction to prevent path traversal
            File candidateDir = constructSecurePath(layerDir, sanitizedCanonicalName);

            if (candidateDir.exists() && candidateDir.isDirectory()) {
                logger.debug("Found stencil directory in layer: {}",
                        SanitizeUtil.forLog(candidateDir.getAbsolutePath()));
                return candidateDir.getAbsolutePath();
            }
        }

        // 見つからない場合はデフォルトのパス（下位互換性）
        File defaultDir = constructSecurePath(getStencilMasterStorageDir(), sanitizedCanonicalName);
        return defaultDir.getAbsolutePath();
    }

    /** 
     * 
     */
    protected void parseTypes() {

        for (final Map.Entry<String, Object> entry : context.entrySet()) {
            if (null == entry) {
                continue;
            }
            if (StringUtils.isEmpty(entry.getKey())) {
                continue;
            }
            if (null == entry.getValue()) {
                continue;
            }

            if (entry.getValue() instanceof String) {
                final StringContent content = StringContent.string(entry.getValue().toString());
                context.put(entry.getKey(), content);
                continue;
            }
        }
    }

    protected StencilSettingsYml getSsYmlRecurive(final File file) {

        if (false == file.exists()) {
            throw new MirelSystemException(
                    "ステンシル定義が見つかりません。ファイル：" + context.getStencilCanonicalName() + "/" + file.getName(), null);
        }

        // load as stencil-settings.
        // NOTE: File path validation is performed by caller (constructSecurePath or
        // sanitization)
        // The file parameter comes from validated sources within the stencil storage
        // directory
        StencilSettingsYml settings = null;
        FileSystemResource fileResource = new FileSystemResource(file);
        try (InputStream stream = fileResource.getInputStream()) {
            LoaderOptions options = new LoaderOptions();
            settings = StencilSettingsReader.read(stream, options);
        } catch (final ConstructorException e) {
            e.printStackTrace();
            String msg = "yamlの読込でエラーが発生しました。";
            if (isDebugMode()) {
                msg += "debug log:" + e.getLocalizedMessage();
            }
            throw new MirelApplicationException(msg, e);
        } catch (final IOException e) {
            e.printStackTrace();
            throw new MirelSystemException("yamlの読込で入出力エラーが発生しました。", e);
        }

        // NOTE:
        // 親設定のマージはgetStencilSettings()のmergeParentStencilSettingsUnified()で統一的に処理されます

        return settings;

    }

    protected boolean isDebugMode() {
        return true;
    }

    public StencilSettingsYml getStencilSettings() {
        if (resolvedSettings != null) return resolvedSettings;
        try {
            source = StencilSource.resolve(context.getStencilCanonicalName(), context.getSerialNo(), resourcePatternResolver,durable);
            try (InputStream input = source.settings().getInputStream()) {
                var settings = StencilSettingsReader.read(input);
                Assert.notNull(settings.getStencil().getConfig(), "stencil.config is required");
                settings.getStencil().getConfig().setSerial(context.getSerialNo());
                mergeParentStencilSettingsUnified(settings);
                resolvedSettings = settings;
                return settings;
            }
        } catch (IOException e) {
            throw new MirelSystemException(e.getMessage(), e);
        }
    }

    private void mergeParentStencilSettingsUnified(StencilSettingsYml childSettings) {
        if (childSettings == null || childSettings.getStencil() == null) {
            logger.debug("[MERGE_UNIFIED] childSettings is null or has no stencil config");
            return;
        }

        String stencilCanonicalName = context.getStencilCanonicalName();
        if (StringUtils.isEmpty(stencilCanonicalName)) {
            logger.debug("[MERGE_UNIFIED] stencilCanonicalName is empty");
            return;
        }

        logger.debug("[MERGE_UNIFIED] Starting parent merge for: {}", SanitizeUtil.forLog(stencilCanonicalName));

        // パス分解: /user/project/module_service → ["user", "project", "module_service"]
        String[] pathSegments = stencilCanonicalName.split("/");
        List<String> segments = new ArrayList<>();
        for (String segment : pathSegments) {
            if (!StringUtils.isEmpty(segment)) {
                segments.add(segment);
            }
        }

        logger.debug("[MERGE_UNIFIED] Path segments: {}", SanitizeUtil.forLog(segments));

        // 親階層を下から上へ検索（module_service → project → user）
        for (int i = segments.size() - 1; i >= 1; i--) {
            List<String> parentSegments = segments.subList(0, i);
            String parentPath = "/" + String.join("/", parentSegments);

            logger.debug("[MERGE_UNIFIED] Searching parent settings at: {}", parentPath);

            // 親設定を検索（レイヤード検索）
            StencilSettingsYml parentSettings = findParentStencilSettings(parentPath);

            if (parentSettings != null &&
                    parentSettings.getStencil() != null &&
                    parentSettings.getStencil().getDataDomain() != null) {

                int parentDataDomainSize = parentSettings.getStencil().getDataDomain().size();
                logger.info("[MERGE_UNIFIED] Merging {} dataDomain entries from parent: {}",
                        parentDataDomainSize, parentPath);

                // 親のdataDomainを子にマージ（子の定義が優先される）
                childSettings.appendDataElementSublist(parentSettings.getStencil().getDataDomain());

                logger.debug("[MERGE_UNIFIED] Successfully merged parent dataDomain from: {}", parentPath);
            } else {
                logger.debug("[MERGE_UNIFIED] No parent settings found at: {}", parentPath);
            }
        }

        logger.debug("[MERGE_UNIFIED] Parent merge completed");
    }

    /**
     * 親ステンシル設定を検索（Phase 2-1）
     * レイヤード検索: user → standard の順（samplesは親検索スキップ）
     * 
     * @param parentPath
     *            親パス（例: "/user/project"）
     * @return 見つかった親設定、またはnull
     */
    private StencilSettingsYml findParentStencilSettings(String parentPath) {
        logger.debug("[FIND_PARENT] Searching for parent: {}", parentPath);

        // レイヤー検索: user → standard の順（samplesはclasspathなのでスキップ）
        if (durable != null) {
            var shared=durable.common(parentPath);
            if (shared.isPresent()) return StencilSettingsReader.read(shared.get());
        }
        String[] searchLayers = {
                durable == null ? StorageConfig.getUserStencilDir() : null,
                StorageConfig.getStandardStencilDir()
        };

        for (String layerDir : searchLayers) {
            if (layerDir == null || layerDir.isBlank() || layerDir.startsWith("classpath:")) {
                // classpathレイヤーは親検索スキップ（ディレクトリ構造が異なる）
                logger.debug("[FIND_PARENT] Skipping classpath layer: {}", layerDir);
                continue;
            }

            logger.debug("[FIND_PARENT] Searching in layer: {}", layerDir);

            // Resolve parent settings under the same local layer boundary as revision files.
            Path parentPathInLayer = StencilSource.safeResolve(Path.of(layerDir),
                    StencilSource.canonical(parentPath).substring(1));
            File parentDir = parentPathInLayer.toFile();
            if (!Files.isDirectory(parentPathInLayer, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;

            File[] parentSettingsFiles = parentDir.listFiles((dir, name) -> name.endsWith("_stencil-settings.yml"));

            if (parentSettingsFiles != null && parentSettingsFiles.length > 0) {
                // 最初に見つかった親設定を使用
                java.util.Arrays.sort(parentSettingsFiles);
                File parentSettingsFile = parentSettingsFiles[0];
                logger.debug("[FIND_PARENT] Found parent settings file: {}",
                        parentSettingsFile.getName());

                Path parentSettingsPath = StencilSource.safeResolve(parentPathInLayer, parentSettingsFile.getName());
                if (!Files.isRegularFile(parentSettingsPath, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    throw new IllegalArgumentException("共通ステンシル設定が不正です");
                try (InputStream stream = Files.newInputStream(parentSettingsPath, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    LoaderOptions options = new LoaderOptions();
                    StencilSettingsYml parentSettings = StencilSettingsReader.read(stream, options);

                    logger.info("[FIND_PARENT] Loaded parent settings from: {}",
                            parentSettingsFile.getName());
                    return parentSettings;

                } catch (Exception e) {
                    logger.warn("[FIND_PARENT] Failed to load parent settings from {}: {}",
                            parentSettingsFile.getName(), e.getMessage());
                }
            } else {
                logger.debug("[FIND_PARENT] No *_stencil-settings.yml found in: {}", parentPathInLayer);
            }
        }

        logger.debug("[FIND_PARENT] No parent settings found for: {}", parentPath);
        return null;
    }

    protected static String createGenerateId() {
        return DateUtil.toString(new Date(), "yyMMddHHmmssSSS") + "-" + java.util.UUID.randomUUID();
    }

    protected static String createOutputFileDir(final String generateId) {
        // getAppStorageDir()は既に完全なパスを返すので、convertStorageToFileDirは不要
        return getAppStorageDir() + "/output/" + generateId;
    }

    public static String getStencilMasterStorageDir() {
        final String stencilMasterDir = "/stencil";
        return StringUtils.join(getAppStorageDir(), stencilMasterDir);
    }

    // TODO: ProMarkerStorageConfig -> ProMarkerStorageUtil
    public static String getAppStorageDir() {
        // StorageConfigから正しいパスを取得
        return StorageConfig.getStorageDir() + "/apps/promarker";
    }

    public static String getOutputBaseStorageDir() {
        return getAppStorageDir() + "/output";
    }

    public static String convertStorageToFileDir(final String storageDir) {
        return StorageUtil.getBaseDir() + "/" + storageDir;
    }

    public List<String> getSerialNos() {
        try {
            return StencilSource.versions(context.getStencilCanonicalName(), resourcePatternResolver,durable);
        } catch (IOException e) {
            throw new MirelSystemException("版一覧を取得できません", e);
        }
    }

    protected static boolean isSerialNoDir(File file) {
        if (null == file) {
            return false;
        }

        if (false == file.exists()) {
            return false;
        }

        if (false == file.isDirectory()) {
            return false;
        }

        if (false == isSerialNoVal(file.getName())) {
            return false;
        }

        return true;
    }

    protected static boolean isSerialNoVal(String serialNo) {
        if (StringUtils.isEmpty(serialNo)) {
            return false;
        }
        return serialNo.matches(REGEX);
    }

    public String getSerialNo() {
        return context.getSerialNo();
    }
}
