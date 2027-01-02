package jp.vemi.mirel.apps.mste.domain.service;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Node;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.domain.dao.entity.MsteStencil;
import jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository;
import jp.vemi.mirel.apps.mste.domain.dto.SaveStencilParameter;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import jp.vemi.ste.domain.engine.StencilSource;

/** Local editor storage. Stage outside all searchable layers, then publish by rename. */
@Component
public class StencilRevisionStore {
    private final MsteStencilRepository repository;
    private final TransactionTemplate tx;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private JdbcStencilRevisionAuthority durable;

    public StencilRevisionStore(MsteStencilRepository repository, TransactionTemplate tx) {
        this.repository = repository;
        this.tx = tx;
    }

    private static Path directory(String id) throws IOException {
        Path base = Path.of(StorageConfig.getUserStencilDir()).toAbsolutePath().normalize();
        Path target = StencilSource.safeResolve(base, StencilSource.canonical(id).substring(1)).normalize();
        if (!target.startsWith(base) || target.equals(base))
            throw new IllegalArgumentException("ステンシルIDが不正です");
        return Files.createDirectories(target);
    }

    private static LoaderOptions options() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return options;
    }

    private static Node field(Node parent, String key) {
        if (parent instanceof MappingNode mapping) {
            for (var pair : mapping.getValue()) {
                if (pair.getKeyNode() instanceof ScalarNode k && key.equals(k.getValue()))
                    return pair.getValueNode();
            }
        }
        return null;
    }

    private static String withRevision(String text, String id, String serial) {
        var parser = new Yaml(new SafeConstructor(options()));
        Node root = parser.compose(new java.io.StringReader(text));
        Node config = field(field(root, "stencil"), "config");
        if (!(field(config, "name") instanceof ScalarNode name) || name.getValue().isBlank())
            throw new IllegalArgumentException("stencil.config.name が必要です");
        if (!(field(config, "id") instanceof ScalarNode logicalId)
                || !id.equals(StencilSource.canonical(logicalId.getValue())) && !("/samples" + id).equals(logicalId.getValue()))
            throw new IllegalArgumentException("stencil.config.id と保存先が一致しません");
        if (!(field(config, "serial") instanceof ScalarNode revision) || revision.getAnchor() != null)
            throw new IllegalArgumentException("stencil.config.serial が必要です");
        // SnakeYAML marks count Unicode code points, not UTF-16 units. Keep comments and formatting.
        int start = text.offsetByCodePoints(0, revision.getStartMark().getIndex());
        int end = text.offsetByCodePoints(0, revision.getEndMark().getIndex());
        return text.substring(0, start) + serial + text.substring(end);
    }

    static String nextSerial(String date, List<String> versions) {
        String latest = versions.stream().filter(v -> v.startsWith(date)).max(String::compareTo).orElse(date);
        return latest.length() == date.length() || latest.endsWith("Z") ? latest + "A"
                : latest.substring(0, latest.length()-1) + (char)(latest.charAt(latest.length()-1)+1);
    }

    /** Common validation for local and durable paths. No file is visible before publication. */
    static Map<String,String> prepareFiles(SaveStencilParameter request,String id,String serial) {
        if (request.getFiles() == null || request.getConfig() == null)
            throw new IllegalArgumentException("config と files が必要です");
        Map<String,String> files = new TreeMap<>();
        for (var file : request.getFiles()) {
            String path=file.getPath();
            if (path==null || path.isBlank() || path.indexOf(0)>=0 || path.contains("\\") || path.startsWith("/") || path.matches("^[a-zA-Z]:.*")
                    || Arrays.stream(path.split("/",-1)).anyMatch(x -> x.isBlank() || x.equals(".") || x.equals("..")))
                throw new IllegalArgumentException("不正な相対パスです");
            String text=file.getContent();
            if (text==null || text.indexOf(0)>=0 || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text))
                throw new IllegalArgumentException("UTF-8 テキストのみ保存できます");
            if (path.equals(StencilSource.SETTINGS)) text=withRevision(text,id,serial);
            if (path.endsWith(".ftl")) {
                try { jp.vemi.ste.domain.engine.StencilTemplateSecurity.validate(text); }
                catch (IOException e) { throw new IllegalArgumentException("不正なテンプレートです",e); }
            }
            if (files.putIfAbsent(path,text)!=null) throw new IllegalArgumentException("重複した相対パスです");
        }
        for (String path : files.keySet()) {
            int slash=path.indexOf('/');
            while (slash>=0) {
                if (files.containsKey(path.substring(0,slash))) throw new IllegalArgumentException("ファイルとディレクトリの重複です");
                slash=path.indexOf('/',slash+1);
            }
        }
        boolean nested=files.keySet().stream().anyMatch(p -> p.startsWith("files/"));
        if (files.keySet().stream().noneMatch(p -> p.endsWith(".ftl") && (!nested || p.startsWith("files/"))))
            throw new IllegalArgumentException("テンプレートが必要です");
        if (!files.containsKey(StencilSource.SETTINGS)) throw new IllegalArgumentException("stencil-settings.yml が必要です");
        var config=StencilSettingsReader.read(files.get(StencilSource.SETTINGS)).getStencil().getConfig();
        if (!serial.equals(config.getSerial())) throw new IllegalArgumentException("保存先と版の定義が一致しません");
        return files;
    }

    public synchronized String save(SaveStencilParameter request) throws IOException {
        String id = StencilSource.canonical(request.getStencilId());
        if (durable != null) return durable.save(id,request.isCreateOnly(),serial -> prepareFiles(request,id,serial));
        if (request.getFiles() == null || request.getConfig() == null)
            throw new IllegalArgumentException("config と files が必要です");
        Path dir = directory(id);
        Path work = Files.createDirectories(Path.of(StorageConfig.getUserStencilDir()).toAbsolutePath()
                .normalize().resolveSibling(".promarker-work"));
        try (var channel = FileChannel.open(work.resolve("save.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            String date = LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"));
            var versions = StencilSource.versions(id, new org.springframework.core.io.support.PathMatchingResourcePatternResolver());
            if (request.isCreateOnly() && (!versions.isEmpty() || repository.existsById(id)))
                throw new IllegalArgumentException("同じIDのステンシルが既に存在します");
            String serial = nextSerial(date,versions);
            if (Files.exists(dir.resolve(serial), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("版番号が既に使用されています");
            Path stage = Files.createTempDirectory(work, "draft-");
            try {
                var files=prepareFiles(request,id,serial);
                for (var file : files.entrySet()) {
                    Path target=StencilSource.safeResolve(stage,file.getKey()).normalize();
                    Files.createDirectories(target.getParent());
                    Files.writeString(target,file.getValue(),StandardOpenOption.CREATE_NEW);
                }
                var settings=StencilSettingsReader.read(files.get(StencilSource.SETTINGS));
                MsteStencil entry = new MsteStencil();
                entry.setStencilCd(id);
                entry.setStencilName(settings.getStencil().getConfig().getName());
                entry.setItemKind("1");
                entry.setSort(0);
                Path target = dir.resolve(serial);
                try {
                    tx.executeWithoutResult(status -> {
                        repository.saveAndFlush(entry);
                        try {
                            Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    });
                } catch (RuntimeException e) {
                    if (!Files.exists(stage)) FileSystemUtils.deleteRecursively(target);
                    throw e;
                }
                return serial;
            } finally {
                FileSystemUtils.deleteRecursively(stage);
            }
        }
    }

    public synchronized void saveCommon(String categoryId, String text) throws IOException {
        var parsed = StencilSettingsReader.read(text);
        if (parsed == null || parsed.getStencil() == null || parsed.getStencil().getDataDomain() == null)
            throw new IllegalArgumentException("stencil.dataDomain が必要です");
        if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw new IllegalArgumentException("UTF-8 テキストのみ保存できます");
        if (durable != null) { durable.saveCommon(categoryId,text); return; }
        Path dir = directory(categoryId);
        Path target;
        try (var paths = Files.list(dir)) {
            target = paths.filter(p -> p.getFileName().toString().endsWith("_stencil-settings.yml"))
                    .sorted().findFirst().orElse(dir.resolve("common_stencil-settings.yml"));
        }
        Path temp = Files.createTempFile(dir, ".settings-", ".tmp");
        try {
            Files.writeString(temp, text);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!Files.readString(target).equals(text)) throw new IOException("共通設定が一致しません");
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
